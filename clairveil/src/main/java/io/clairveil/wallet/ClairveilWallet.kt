package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.planning.BatchInputSelector
import io.clairveil.core.planning.ClairveilPlanner
import io.clairveil.core.planning.TransferInputSelection
import io.clairveil.core.planning.TransferPlanAction
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.operation.PrivacyNoteInventory
import io.clairveil.operation.PrivacyScanProgress
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.operation.v2.SelectedInputsAlreadySpent
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.storage.StoredNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Account-scoped V2 wallet API. Borrowed material/stores remain host-owned; no background signing. */
public class ClairveilWallet private constructor(
    private val session: WalletSession,
    private val projection: HelperProjection? = null
) : ClairveilWalletReader {
    public constructor(
        trust: V2RuntimeTrust,
        api: ClairveilPrivacyReadApi,
        material: PrivacyMaterial,
        storage: ClairveilStorage,
        proving: ClairveilProving,
        decodeAddress: (String) -> ByteArray,
        fundingPrincipal: suspend () -> ByteArray,
        submitter: (AuditProofSnapshotSource) -> ClairveilV2Submitter,
        nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
    ) : this(WalletSession(trust, api, material, storage, proving, decodeAddress, fundingPrincipal, submitter, nowUnix))

    private val material get() = session.material
    private val notes get() = session.notes
    private val proofs get() = session.proofs
    private val planner = ClairveilPlanner

    override suspend fun refreshBalance(asset: AssetId, maxPages: Int): PrivacyBalanceSnapshot = session.reads.refreshBalance(asset, maxPages)
    override suspend fun synchronize(maxPages: Int): PrivacyScanProgress = session.reads.synchronize(maxPages)
    override suspend fun knownNotes(asset: AssetId?): List<StoredNote> = session.reads.knownNotes(asset)
    override suspend fun runtime(): V2RuntimeSnapshot = session.reads.runtime()
    public suspend fun inventory(asset: AssetId? = null): PrivacyNoteInventory = session.reads.inventory(asset)

    /** Known notes only. Does not discover incoming payments or distinguish missing evidence from a zero total. */
    @Deprecated("Use refreshBalance(asset) for a wallet balance, or inventory(asset) for known notes only.")
    public suspend fun balance(asset: AssetId): BaseUnits = inventory(asset).available.fold(BaseUnits.ZERO) { sum, note -> sum + note.note.amount }

    public suspend fun prepareDeposit(asset: AssetId, amount: BaseUnits, expiresAtUnix: Long, memo: String? = null): ClairveilPreparedTransaction = prepareOnWorker {
        check(projection == null) { "A helper continuation must prepare a transfer or withdrawal" }
        deposit(asset, amount, expiresAtUnix, memo, ClairveilTransactionAction.DEPOSIT)
    }

    private suspend fun deposit(asset: AssetId, amount: BaseUnits, expiresAtUnix: Long, memo: String?, action: ClairveilTransactionAction): ClairveilPreparedTransaction {
        proofs.requireEnabled(AuditKind.DEPOSIT)
        val snapshot = snapshotForAsset(asset)
        val output = createNote(asset, Amount128.fromBaseUnits(amount).toBaseUnits(), material.shieldedAddress, memo)
        return proofs.prepare(snapshot, AuditKind.DEPOSIT, action, emptyList(), listOf(output), expiresAtUnix, session.fundingPrincipal())
    }

    /** Prepares exactly one approved step: zero-note deposit, self-merge, or the final transfer. */
    public suspend fun prepareTransferStep(recipient: TransferRecipient, expiresAtUnix: Long, disclosure: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(), selfView: Boolean = true): ClairveilPreparedTransaction {
        val options = disclosure.copy(targetPubKey = disclosure.targetPubKey.copyOf())
        return prepareOnWorker {
            // The final transfer circuit is required even when planning would first create a zero note.
            proofs.requireEnabled(AuditKind.TRANSFER)
            val payment = validatePayment(recipient, options)
            val projected = projection?.take(payment.assetId)
            prepareTransfer(payment, expiresAtUnix, options, selfView, false, projected)
        }
    }

    /**
     * Prepare (never sign) a follow-up only after this confirmed helper's inputs AND owned outputs are observed.
     * Return the preparation from prepareWithdrawStep or prepareTransferStep on the callback receiver.
     * It must spend the observed output, and approval is enabled only after it is returned. The
     * continuation discards an abandoned or rejected unsubmitted preparation. Null means wait, not resubmit.
     */
    public suspend fun prepareAfterHelper(
        previous: ClairveilPreparedTransaction,
        maxPages: Int = 1000,
        prepare: suspend ClairveilWallet.() -> ClairveilPreparedTransaction
    ): ClairveilPreparedTransaction? {
        val receipt = checkNotNull(previous.confirmedHelperReceipt) { "Helper has no verified submission result" }
        return prepareAfterHelper(requireNotNull(previous.helperEffects), receipt.txHash, receipt, maxPages, prepare)
    }

    /** Restart path: use effects and expected signed hash from the SAME durable intent, and its independently verified receipt. */
    public suspend fun prepareAfterHelper(
        effects: ClairveilHelperEffects,
        expectedTxHash: String,
        receipt: TxResult,
        maxPages: Int = 1000,
        prepare: suspend ClairveilWallet.() -> ClairveilPreparedTransaction
    ): ClairveilPreparedTransaction? {
        require(projection == null) { "Cannot nest helper continuations" }
        require(effects.scope == session.scope) { "Helper belongs to another wallet or network" }
        require(expectedTxHash.isNotBlank() && expectedTxHash.equals(receipt.txHash, true)) { "Receipt does not match the journaled helper" }
        require(maxPages > 0 && (receipt.heightOrBlock ?: 0L) > 0)
        val enabled = session.proving.artifacts.enabledCircuits
        if (AuditFieldCircuit.TRANSFER !in enabled && AuditFieldCircuit.WITHDRAW !in enabled) {
            throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "No audit circuit is enabled for a helper continuation")
        }
        val observed = if (effects.recoveryOutputs.isEmpty()) {
            discoverHelper(effects, receipt, maxPages)
        } else {
            try {
                PointHelperProjection.observe(session, effects, receipt) {
                    val found = discoverHelper(effects, receipt, maxPages) ?: return@observe null
                    try { found.take(effects.asset).companionCandidates() } finally { found.close() }
                }
            } catch (_: PointHelperProjection.Unavailable) {
                // This node cannot serve pinned point reads. Never fall back on a conflicting or spent output.
                discoverHelper(effects, receipt, maxPages)
            }
        } ?: return null
        var returned: ClairveilPreparedTransaction? = null
        var failure: Throwable? = null
        return try {
            material.requireOpen()
            ClairveilWallet(session, observed).prepare().also { step ->
                returned = step
                currentCoroutineContext().ensureActive()
                observed.accept(step)
            }
        } catch (_: HelperDiscoveryPending) {
            null
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            val abandoned = observed.close()
            for (step in listOfNotNull(abandoned, returned.takeIf { failure != null }).distinct()) {
                try { step.discardIfUnsubmitted() } catch (cleanup: Throwable) {
                    if (failure == null) throw cleanup
                    failure.addSuppressed(cleanup)
                }
            }
        }
    }

    private suspend fun discoverHelper(effects: ClairveilHelperEffects, receipt: TxResult, maxPages: Int): HelperProjection? =
        HelperProjection.observe(effects, receipt, refreshBalance(effects.asset, maxPages))

    /** Helpers are user-paid transfers/deposits. Only the exact-note final withdrawal can be relayed. */
    public suspend fun prepareWithdrawStep(asset: AssetId, amount: BaseUnits, recipient: String, expiresAtUnix: Long, relayed: Boolean = false, selfView: Boolean = true): ClairveilPreparedTransaction = prepareOnWorker {
        // Avoid preparing helpers for a final withdrawal this wallet cannot prove.
        proofs.requireEnabled(AuditKind.WITHDRAW)
        Amount128.fromBaseUnits(amount).requirePositive()
        val principal = session.decodeAddress(recipient)
        val projected = projection?.take(asset)
        val available = if (projected == null) notes.available(asset) else null
        val exact = if (projected == null) planner.findExactWithdrawNote(requireNotNull(available), asset, amount) else projected.primary.takeIf { it.note.amount == amount }?.asCandidate()
        if (exact == null) return@prepareOnWorker prepareTransfer(TransferRecipient(material.shieldedAddress, asset, amount), expiresAtUnix, TransferDisclosureOptions.allPrivate(), selfView, true, projected, available)
        val snapshot = snapshotForAsset(asset)
        val inputs = notes.withPaths(listOf(exact), snapshot)
        return@prepareOnWorker proofs.prepare(snapshot, AuditKind.WITHDRAW, ClairveilTransactionAction.WITHDRAW, inputs, emptyList(), expiresAtUnix, principal, relayed = relayed, helper = projected?.evidence(session.api))
    }

    /** A single 1..16 / 1..32 proof, not a loop of ordinary transfer transactions. */
    public suspend fun prepareBatchTransfer(recipients: List<TransferRecipient>, expiresAtUnix: Long, disclosures: List<TransferDisclosureOptions> = List(recipients.size.coerceAtMost(32)) { TransferDisclosureOptions.allPrivate() }, selfView: Boolean = true): ClairveilPreparedTransaction {
        check(projection == null) { "A helper continuation must prepare a transfer or withdrawal" }
        proofs.requireEnabled(AuditKind.BATCH_TRANSFER)
        require(recipients.isNotEmpty() && recipients.size <= 32 && recipients.size == disclosures.size)
        val requested = recipients.toList()
        val options = disclosures.map { it.copy(targetPubKey = it.targetPubKey.copyOf()) }
        return prepareOnWorker { prepareBatch(requested.mapIndexed { i, payment -> validatePayment(payment, options[i]) }, options, expiresAtUnix, selfView) }
    }

    private suspend fun prepareBatch(requested: List<TransferRecipient>, options: List<TransferDisclosureOptions>, expiresAtUnix: Long, selfView: Boolean): ClairveilPreparedTransaction {
        val asset = requested.first().assetId
        require(requested.all { it.assetId == asset })
        val target = Amount128.sum(requested.map { it.amount }).toBaseUnits()
        val selected = BatchInputSelector.select(notes.available(asset), target, allowChange = requested.size < 32)
        val change = Amount128.sum(selected.map { it.note.amount }).toBaseUnits() - target
        val payments = requested + if (!change.isZero()) listOf(TransferRecipient(material.shieldedAddress, asset, change)) else emptyList()
        require(payments.size <= 32) { "Batch has no remaining output slot for change" }
        val snapshot = snapshotForAsset(asset)
        val inputs = notes.withPaths(selected, snapshot)
        val outputs = payments.map { createNote(asset, it.amount, it.address, it.memo) }
        return proofs.prepare(
            snapshot,
            AuditKind.BATCH_TRANSFER,
            ClairveilTransactionAction.BATCH_TRANSFER,
            inputs,
            outputs,
            expiresAtUnix,
            disclosure = options + if (payments.size > requested.size) listOf(TransferDisclosureOptions.allPrivate()) else emptyList(),
            selfView = selfView
        )
    }

    private fun validatePayment(payment: TransferRecipient, disclosure: TransferDisclosureOptions): TransferRecipient {
        val address = ShieldedAddressCodec.decode(payment.address.encoded)
        require(address.prefix == material.shieldedAddress.prefix && address.spendPublicKey == payment.address.spendPublicKey && address.viewPublicKey == payment.address.viewPublicKey) { "Invalid recipient for this wallet network" }
        require(io.clairveil.core.encoding.v2.V2Encoding.utf8(payment.memo.orEmpty()).size <= io.clairveil.core.note.v2.V2NoteCodec.MEMO_CAPACITY) { "Memo exceeds 128 UTF-8 bytes" }
        if (disclosure.targetPubKey.isNotEmpty()) io.clairveil.core.crypto.GoClairveilCompat.decodePoint(disclosure.targetPubKey)
        return payment.copy(address = address)
    }

    private suspend fun prepareTransfer(
        recipient: TransferRecipient,
        expiresAtUnix: Long,
        disclosure: TransferDisclosureOptions,
        selfView: Boolean,
        withdrawing: Boolean,
        projected: HelperProjection.Selection?,
        inventory: List<SpendableNote>? = null
    ): ClairveilPreparedTransaction {
        // A withdrawal helper must ultimately produce a transfer, not an unusable zero note.
        proofs.requireEnabled(AuditKind.TRANSFER)
        suspend fun prepareSelected(selection: TransferInputSelection): ClairveilPreparedTransaction {
            if (selection.needsZeroDummy) {
                return deposit(recipient.assetId, BaseUnits.ZERO, expiresAtUnix, null, ClairveilTransactionAction.CREATE_ZERO_NOTE)
            }
            val plan = planner.planSelectedStep(selection, recipient, material.shieldedAddress)
            val snapshot = snapshotForAsset(recipient.assetId)
            val inputs = notes.withPaths(plan.inputs, snapshot)
            val payments = plan.recipients + (plan.change ?: TransferRecipient(material.shieldedAddress, recipient.assetId, BaseUnits.ZERO))
            val merge = plan.action == TransferPlanAction.SELF_MERGE
            val outputs = payments.mapIndexed { index, payment -> createNote(payment.assetId, payment.amount, payment.address, if (index == 0 && !merge && !withdrawing) recipient.memo else null) }
            val action = if (merge) ClairveilTransactionAction.MERGE_NOTES else if (withdrawing) ClairveilTransactionAction.PREPARE_WITHDRAW else ClairveilTransactionAction.TRANSFER
            return proofs.prepare(
                snapshot,
                AuditKind.TRANSFER,
                action,
                inputs,
                outputs,
                expiresAtUnix,
                disclosure = listOf(if (merge || withdrawing) TransferDisclosureOptions.allPrivate() else disclosure, TransferDisclosureOptions.allPrivate()),
                selfView = selfView,
                helper = projected?.evidence(session.api),
                allowCompanionReselection = projected != null
            )
        }
        return if (projected == null) {
            val available = inventory ?: notes.available(recipient.assetId)
            prepareSelected(planner.selectTransferInputs(available, recipient.assetId, recipient.amount))
        } else {
            prepareWithHelper(projected, recipient.amount, ::prepareSelected)
        }
    }

    private suspend fun prepareWithHelper(
        projected: HelperProjection.Selection,
        target: BaseUnits,
        prepare: suspend (TransferInputSelection) -> ClairveilPreparedTransaction
    ): ClairveilPreparedTransaction {
        val primary = projected.primary.asCandidate()
        fun select(known: List<StoredNote>): TransferInputSelection? {
            if (known.fold(BaseUnits.ZERO) { total, row -> total + row.note.amount } < target) return null
            return planner.selectWithHelper(primary, known.map(StoredNote::asCandidate), target)
        }
        var candidates = projected.companionCandidates()
        val selected = select(candidates) ?: run {
            // A restored wallet may be missing a companion. Discover once without switching the required input.
            val recover = requireNotNull(projected.recoverCompanions) { "No eligible partner for the confirmed helper output" }
            candidates = recover() ?: throw HelperDiscoveryPending()
            requireNotNull(select(candidates)) { "No eligible partner for the confirmed helper output after reconciliation" }
        }
        try {
            return prepare(selected)
        } catch (spent: SelectedInputsAlreadySpent) {
            val companion = requireNotNull(selected.inputs.single { it.commitment != primary.commitment }.nullifier)
            if (spent.nullifiers != setOf(companion)) throw spent
            // Only a positively spent companion at the initial preflight permits one alternate.
            // Later spend/approval races, malformed evidence and the primary input never reselect.
            val alternative = select(candidates.filterNot { it.nullifier == companion }) ?: throw spent
            return prepare(alternative)
        }
    }

    private class HelperDiscoveryPending : Exception()

    private suspend fun prepareOnWorker(block: suspend () -> ClairveilPreparedTransaction): ClairveilPreparedTransaction {
        var prepared: ClairveilPreparedTransaction? = null
        try {
            return withContext(Dispatchers.IO) {
                block().also {
                    prepared = it
                    projection?.issue(it)
                }
            }
        } catch (error: Throwable) {
            prepared?.let { transaction ->
                try { transaction.discardIfUnsubmitted() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            }
            throw error
        }
    }

    private suspend fun snapshotForAsset(asset: AssetId) = coroutineScope {
        val snapshot = async { session.snapshots.load() }
        val mapping = session.api.getAssetByDenom(asset.value)
        require(mapping.asset.canonicalDenom == asset.value && mapping.asset.assetId == io.clairveil.core.types.Bytes32.from(io.clairveil.core.crypto.GoClairveilCompat.canonicalBytes(io.clairveil.core.crypto.GoClairveilCompat.assetIdField(asset.value)))) { "Asset registry mismatch" }
        snapshot.await()
    }

    private fun createNote(asset: AssetId, amount: BaseUnits, recipient: io.clairveil.core.account.ShieldedAddress, memo: String? = null): ClairveilNote {
        val note = session.proving.cryptography.createNote(asset, amount, recipient, memo)
        io.clairveil.core.note.v2.V2NoteCodec.validate(note)
        require(note.amount == amount && note.assetId == asset && note.recipient == recipient && note.memo.orEmpty() == memo.orEmpty()) { "Crypto backend changed payment intent" }
        return note
    }
}
