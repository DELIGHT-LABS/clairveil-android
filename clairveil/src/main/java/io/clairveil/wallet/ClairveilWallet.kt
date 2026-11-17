package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.planning.BatchInputSelector
import io.clairveil.core.planning.ClairveilPlanner
import io.clairveil.core.planning.TransferPlanAction
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.operation.PrivacyNoteInventory
import io.clairveil.operation.PrivacyScanProgress
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Account-scoped V2 wallet API. Borrowed material/stores remain host-owned; no background signing. */
public class ClairveilWallet(
    trust: V2RuntimeTrust,
    private val api: ClairveilPrivacyReadApi,
    private val material: PrivacyMaterial,
    storage: ClairveilStorage,
    private val proving: ClairveilProving,
    private val decodeAddress: (String) -> ByteArray,
    private val fundingPrincipal: suspend () -> ByteArray,
    submitter: (AuditProofSnapshotSource) -> ClairveilV2Submitter,
    private val nowUnix: () -> Long = { System.currentTimeMillis() / 1000 }
) : ClairveilWalletReader {
    private val runtime = ClairveilV2RuntimeLoader(api, trust)
    private val snapshots = AuditProofSnapshotSource {
        val state = runtime.load()
        require(!state.schedule.halted) { "V2 runtime is halted" }
        proving.artifacts.snapshot(state)
    }
    private val reservations = storage.manager(PrivacyNoteScope.auditV2(trust.chainId, "privacy", material.shieldedAddress.encoded, trust.networkNonce))
    private val reader = ClairveilV2Reader(trust, api, storage.notes, proving.cryptography, runtime, reservations)
    private val reads = AccountWalletReads(reader, material)
    private val notes = WalletNoteInventory(reader, api, material)
    private val proofs = WalletProofPreparer(material, api, storage, proving, snapshots, reservations, submitter(snapshots), nowUnix)
    private val planner = ClairveilPlanner

    init { require(proving.artifacts.identity == trust.circuitIdentity) { "Local artifacts differ from trusted network" } }

    override suspend fun refreshBalance(asset: AssetId, maxPages: Int): PrivacyBalanceSnapshot = reads.refreshBalance(asset, maxPages)
    override suspend fun synchronize(maxPages: Int): PrivacyScanProgress = reads.synchronize(maxPages)
    override suspend fun knownNotes(asset: AssetId?): List<StoredNote> = reads.knownNotes(asset)
    override suspend fun runtime(): V2RuntimeSnapshot = reads.runtime()
    public suspend fun inventory(asset: AssetId? = null): PrivacyNoteInventory = reads.inventory(asset)

    /** Known notes only. Does not discover incoming payments or distinguish missing evidence from a zero total. */
    @Deprecated("Use refreshBalance(asset) for a wallet balance, or inventory(asset) for known notes only.")
    public suspend fun balance(asset: AssetId): BaseUnits = inventory(asset).available.fold(BaseUnits.ZERO) { sum, note -> sum + note.note.amount }

    public suspend fun prepareDeposit(asset: AssetId, amount: BaseUnits, expiresAtUnix: Long, memo: String? = null): ClairveilPreparedTransaction = prepareOnWorker {
        deposit(asset, amount, expiresAtUnix, memo, ClairveilTransactionAction.DEPOSIT)
    }

    private suspend fun deposit(asset: AssetId, amount: BaseUnits, expiresAtUnix: Long, memo: String?, action: ClairveilTransactionAction): ClairveilPreparedTransaction {
        val snapshot = snapshots.load()
        validateAsset(asset)
        val output = createNote(asset, Amount128.fromBaseUnits(amount).toBaseUnits(), material.shieldedAddress, memo)
        return proofs.prepare(snapshot, AuditKind.DEPOSIT, action, emptyList(), listOf(output), expiresAtUnix, fundingPrincipal())
    }

    /** Prepares exactly one approved step: zero-note deposit, self-merge, or the final transfer. */
    public suspend fun prepareTransferStep(recipient: TransferRecipient, expiresAtUnix: Long, disclosure: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(), selfView: Boolean = true): ClairveilPreparedTransaction {
        val options = disclosure.copy(targetPubKey = disclosure.targetPubKey.copyOf())
        return prepareOnWorker {
            val payment = validatePayment(recipient, options)
            prepareTransfer(payment, expiresAtUnix, options, selfView, false, notes.available(payment.assetId))
        }
    }

    /** Helpers are user-paid transfers/deposits. Only the exact-note final withdrawal can be relayed. */
    public suspend fun prepareWithdrawStep(asset: AssetId, amount: BaseUnits, recipient: String, expiresAtUnix: Long, relayed: Boolean = false, selfView: Boolean = true): ClairveilPreparedTransaction = prepareOnWorker {
        Amount128.fromBaseUnits(amount).requirePositive()
        val principal = decodeAddress(recipient)
        val available = notes.available(asset)
        val exact = planner.findExactWithdrawNote(available, asset, amount)
        if (exact == null) return@prepareOnWorker prepareTransfer(TransferRecipient(material.shieldedAddress, asset, amount), expiresAtUnix, TransferDisclosureOptions.allPrivate(), selfView, true, available)
        val snapshot = snapshots.load()
        validateAsset(asset)
        val inputs = notes.withPaths(listOf(exact), snapshot)
        return@prepareOnWorker proofs.prepare(snapshot, AuditKind.WITHDRAW, ClairveilTransactionAction.WITHDRAW, inputs, emptyList(), expiresAtUnix, principal, relayed = relayed)
    }

    /** A single 1..16 / 1..32 proof, not a loop of ordinary transfer transactions. */
    public suspend fun prepareBatchTransfer(recipients: List<TransferRecipient>, expiresAtUnix: Long, disclosures: List<TransferDisclosureOptions> = List(recipients.size.coerceAtMost(32)) { TransferDisclosureOptions.allPrivate() }, selfView: Boolean = true): ClairveilPreparedTransaction {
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
        val snapshot = snapshots.load()
        validateAsset(asset)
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

    private suspend fun prepareTransfer(recipient: TransferRecipient, expiresAtUnix: Long, disclosure: TransferDisclosureOptions, selfView: Boolean, withdrawing: Boolean, available: List<SpendableNote>): ClairveilPreparedTransaction {
        val selection = planner.selectTransferInputs(available, recipient.assetId, recipient.amount)
        if (selection.needsZeroDummy) {
            return deposit(recipient.assetId, BaseUnits.ZERO, expiresAtUnix, null, ClairveilTransactionAction.CREATE_ZERO_NOTE)
        }
        val plan = planner.planSelectedStep(selection, recipient, material.shieldedAddress)
        val snapshot = snapshots.load()
        validateAsset(recipient.assetId)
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
            selfView = selfView
        )
    }

    private suspend fun prepareOnWorker(block: suspend () -> ClairveilPreparedTransaction): ClairveilPreparedTransaction {
        var prepared: ClairveilPreparedTransaction? = null
        try {
            return withContext(Dispatchers.IO) { block().also { prepared = it } }
        } catch (error: Throwable) {
            prepared?.let { transaction ->
                try { withContext(kotlinx.coroutines.NonCancellable) { transaction.discard() } } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            }
            throw error
        }
    }

    private suspend fun validateAsset(asset: AssetId) {
        val mapping = api.getAssetByDenom(asset.value)
        require(mapping.asset.canonicalDenom == asset.value && mapping.asset.assetId == io.clairveil.core.types.Bytes32.from(io.clairveil.core.crypto.GoClairveilCompat.canonicalBytes(io.clairveil.core.crypto.GoClairveilCompat.assetIdField(asset.value)))) { "Asset registry mismatch" }
    }

    private fun createNote(asset: AssetId, amount: BaseUnits, recipient: io.clairveil.core.account.ShieldedAddress, memo: String? = null): ClairveilNote {
        val note = proving.cryptography.createNote(asset, amount, recipient, memo)
        io.clairveil.core.note.v2.V2NoteCodec.validate(note)
        require(note.amount == amount && note.assetId == asset && note.recipient == recipient && note.memo.orEmpty() == memo.orEmpty()) { "Crypto backend changed payment intent" }
        return note
    }
}
