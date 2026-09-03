package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferOutputMode
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.BatchTransferSubmitRequest
import io.clairveil.core.Bech32
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilEventDecryptor
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilPlanner
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NullifierStatus
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PreparedWithdrawSubmitRequest
import io.clairveil.core.ScanCursor
import io.clairveil.core.ShieldedAddress
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosureOptions
import io.clairveil.core.TransferPayload
import io.clairveil.core.TransferPlan
import io.clairveil.core.TransferPlanAction
import io.clairveil.core.TransferRecipient
import io.clairveil.core.TransferSubmitRequest
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawPayload
import io.clairveil.core.WithdrawSubmitRequest
import io.clairveil.core.matchesAssetId
import io.clairveil.core.withResolvedAssetId
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.HttpClairveilCosmosApi
import io.clairveil.prover.BatchTransferProverRequest
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.DepositProverRequest
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.UnsupportedClairveilProverClient
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import org.json.JSONObject

public class ClairveilEvmWalletClient(
    public val config: ClairveilEvmWalletConfig,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.evm.toCosmosQueryConfig()),
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
    private val reservationManager: ClairveilNoteReservationManager? = null,
    private val core: ClairveilCore = ClairveilCore(),
    private val transparentBalanceReader: ClairveilEvmTransparentBalanceReader = DefaultClairveilEvmTransparentBalanceReader(config.evm, rpc)
) {
    private val eventDecryptor = ClairveilEventDecryptor(core)
    private val evmClient = ClairveilEvmClient.create(
        config = config.evm,
        rpc = rpc,
        signer = signer,
        prover = prover,
        api = api,
        noteStore = noteStore,
        reservationManager = reservationManager
    )

    public companion object {
        public fun create(
            config: ClairveilEvmWalletConfig,
            signer: EvmSigner,
            rpc: EvmRpcClient = JavaNetEvmRpcClient(config.evm.rpcUrl),
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.evm.toCosmosQueryConfig()),
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
            reservationManager: ClairveilNoteReservationManager? = null,
            transparentBalanceReader: ClairveilEvmTransparentBalanceReader? = null
        ): ClairveilEvmWalletClient = ClairveilEvmWalletClient(
            config = config,
            rpc = rpc,
            signer = signer,
            api = api,
            prover = prover,
            noteStore = noteStore,
            reservationManager = reservationManager,
            transparentBalanceReader = transparentBalanceReader ?: DefaultClairveilEvmTransparentBalanceReader(config.evm, rpc)
        )
    }

    public fun deriveAccount(
        transparentAddress: String,
        transparentPublicKey: ByteArray,
        rootSignature: ByteArray
    ): ClairveilEvmAccount = ClairveilEvmAccounts.deriveFromRootSignature(
        evmAddress = transparentAddress,
        transparentPublicKey = transparentPublicKey,
        rootSignature = rootSignature,
        accountPrefix = config.evm.accountPrefix,
        shieldedAddressPrefix = config.evm.shieldedAddressPrefix,
        core = core
    )

    public suspend fun deriveAccount(
        transparentPublicKey: ByteArray,
        transparentAddress: String? = null
    ): ClairveilEvmAccount {
        val address = transparentAddress?.trim()?.ifBlank { null } ?: signer.address()
        val message = ClairveilEvmAccounts.rootSigningMessageForEvmAddress(
            evmAddress = address,
            transparentPublicKey = transparentPublicKey,
            accountPrefix = config.evm.accountPrefix
        )
        val signature = signer.signRootMessage(message)
        return deriveAccount(
            transparentAddress = address,
            transparentPublicKey = transparentPublicKey,
            rootSignature = signature
        )
    }

    public suspend fun openSession(
        transparentPublicKey: ByteArray,
        transparentAddress: String? = null
    ): ClairveilEvmSession = ClairveilEvmSession(
        account = deriveAccount(
            transparentPublicKey = transparentPublicKey,
            transparentAddress = transparentAddress
        )
    )

    public suspend fun refreshBalance(
        account: ClairveilEvmAccount,
        scannedNotes: List<ClairveilEvmRecoveredNote>
    ): ClairveilEvmBalance {
        val transparent = transparentBalanceReader.read(account)
        val configuredAsset = AssetId(config.evm.denom)
        val spendable = scannedNotes.filter {
            it.spendable() && it.note.matchesAssetId(configuredAsset)
        }
        val shielded = spendable.fold(BaseUnits.ZERO) { acc, note -> acc + note.note.amount }
        return ClairveilEvmBalance(
            transparentWei = transparent.amount,
            transparentError = transparent.error,
            shieldedBaseUnits = shielded,
            shieldedSpendableNotes = spendable
                .map { it.copy(note = it.note.withResolvedAssetId(configuredAsset)) }
                .sortedBy { it.note.amount.value },
            transparentSource = transparent.source
        )
    }

    public suspend fun scanNotes(
        account: ClairveilEvmAccount,
        request: ClairveilEvmScanRequest = ClairveilEvmScanRequest(
            blockLimit = config.evm.scanBlockRange.toInt(),
            maxPages = config.maxScanPages
        )
    ): ClairveilEvmScanResult {
        ensurePrivacyDeployed("note scan")
        val recovered = linkedMapOf<Bytes32, ClairveilEvmRecoveredNote>()
        val spentNullifiers = linkedSetOf<Bytes32>()
        var cursor: ScanCursor? = ScanCursor(
            chainId = config.evm.chainId,
            heightOrBlock = request.fromBlock,
            limit = request.blockLimit
        )
        var eventCount = 0
        var pages = 0
        while (cursor != null && pages < request.maxPages) {
            val page = evmClient.scanEvents(cursor)
            pages += 1
            eventCount += page.events.size
            val decrypted = eventDecryptor.decrypt(page.events, account.material)
            spentNullifiers += decrypted.spentNullifiers
            decrypted.recoveredNotes.forEach { recoveredNote ->
                val note = recoveredNote.note.withResolvedAssetId(AssetId(config.evm.denom))
                val nullifier = core.nullifier(note, account.material)
                recovered[recoveredNote.commitment] = ClairveilEvmRecoveredNote(
                    note = note,
                    commitment = recoveredNote.commitment,
                    nullifier = nullifier,
                    txHash = recoveredNote.source.txHash,
                    heightOrBlock = recoveredNote.source.height,
                    isSpent = nullifier in spentNullifiers,
                    nullifierStatus = if (nullifier in spentNullifiers) {
                        NullifierUsage.SPENT
                    } else {
                        NullifierUsage.UNKNOWN
                    }
                )
            }
            cursor = page.nextCursor
        }
        val notes = refreshNullifierStatuses(recovered.values.toList())
            .sortedWith(compareBy<ClairveilEvmRecoveredNote> { it.heightOrBlock ?: 0L }.thenBy { it.txHash.orEmpty() })
        val spent = notes.filter { it.isSpent }.map { it.nullifier }.toSet()
        return ClairveilEvmScanResult(
            eventCount = eventCount,
            notes = notes,
            spentNullifiers = spent,
            pagesScanned = pages,
            nextBlock = cursor?.heightOrBlock,
            hasMore = cursor != null
        )
    }

    public suspend fun deposit(
        account: ClairveilEvmAccount,
        amount: BaseUnits,
        memo: String? = null,
        requireTransparentBalance: Boolean = true,
        transparentBalanceReserve: BaseUnits = BaseUnits.ZERO
    ): ClairveilEvmDepositResult {
        val prepared = prepareDeposit(
            account = account,
            amount = amount,
            memo = memo,
            requireTransparentBalance = requireTransparentBalance,
            transparentBalanceReserve = transparentBalanceReserve
        )
        return submitPreparedDeposit(prepared)
    }

    public suspend fun prepareDeposit(
        account: ClairveilEvmAccount,
        amount: BaseUnits,
        memo: String? = null,
        requireTransparentBalance: Boolean = true,
        transparentBalanceReserve: BaseUnits = BaseUnits.ZERO
    ): ClairveilEvmPreparedDeposit {
        ensurePrivacyDeployed("deposit preparation")
        if (requireTransparentBalance) {
            val transparent = transparentBalanceReader.readEvmSpendable(account)
            val balance = transparent.amount
            if (balance == null || transparent.source != ClairveilEvmTransparentBalanceSource.EVM_RPC) {
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "EVM transparent native balance was unavailable before deposit" +
                        transparent.error?.let { ": $it" }.orEmpty()
                )
            }
            val required = amount + transparentBalanceReserve
            if (balance < required.value) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_AMOUNT,
                    "Insufficient transparent native balance: balance=$balance${config.evm.denom}, " +
                        "deposit=${amount.value}${config.evm.denom}, " +
                        "reserve=${transparentBalanceReserve.value}${config.evm.denom}, " +
                        "required=${required.value}${config.evm.denom}"
                )
            }
        }
        val note = core.createNote(
            assetId = AssetId(config.evm.denom),
            amount = amount,
            recipient = account.material.shieldedAddress,
            memo = memo
        )
        val commitment = core.noteCommitment(note)
        val encryptedNote = core.encryptNote(note)
        val request = buildDepositRequest(note, commitment, encryptedNote)
        return ClairveilEvmPreparedDeposit(
            request = request,
            note = note,
            commitment = commitment,
            encryptedNote = encryptedNote,
            amount = amount
        )
    }

    public suspend fun submitPreparedDeposit(
        prepared: ClairveilEvmPreparedDeposit
    ): ClairveilEvmDepositResult {
        ensurePrivacyDeployed("prepared deposit")
        val tx = evmClient.submitDeposit(prepared.request)
        return ClairveilEvmDepositResult(
            tx = tx,
            note = prepared.note,
            commitment = prepared.commitment,
            encryptedNote = prepared.encryptedNote,
            amount = prepared.amount
        )
    }

    private suspend fun buildDepositRequest(
        note: ClairveilNote,
        commitment: Bytes32,
        encryptedNote: EncryptedNote
    ): DepositSubmitRequest {
        val request = DepositSubmitRequest(
            assetId = note.assetId,
            amount = note.amount,
            commitment = commitment,
            encryptedNote = encryptedNote
        )
        ensureDepositProofAbiEnabled()
        val proof = prover.proveDeposit(DepositProverRequest.fromNote(note, commitment))
        return request.copy(proofBytes = proof.proofBytes)
    }

    private fun ensureDepositProofAbiEnabled() {
        if (!config.evm.depositProofAbiEnabled) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "EVM deposit proof is enabled in the wallet flow, but the configured privacy precompile deposit ABI does not accept proof bytes"
            )
        }
    }

    public suspend fun transfer(
        account: ClairveilEvmAccount,
        recipient: ShieldedAddress,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions()
    ): ClairveilEvmTransferResult {
        ensurePrivacyDeployed("transfer")
        val freshNotes = refreshSpentStates(scannedNotes)
        if (autoPlanOptions.enabled) {
            requireAutoSign(autoPlanOptions, "transfer", "executeTransferPlanStep")
            return executePlannedTransfer(
                account = account,
                recipient = recipient,
                amount = amount,
                scannedNotes = freshNotes,
                memo = memo,
                userDisclosureOptions = userDisclosureOptions,
                autoPlanOptions = autoPlanOptions
            )
        }
        val spendable = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes))
        val plan = ClairveilPlanner.planTransfer(
            spendableNotes = spendable,
            recipients = listOf(
                TransferRecipient(
                    address = recipient,
                    assetId = AssetId(config.evm.denom),
                    amount = amount,
                    memo = memo
                )
            ),
            changeAddress = account.material.shieldedAddress
        )
        val prepared = prepareTransferPlan(account, plan, userDisclosureOptions)
        return submitPreparedTransfer(
            prepared = prepared,
            scannedNotes = freshNotes
        )
    }

    public suspend fun prepareTransfer(
        account: ClairveilEvmAccount,
        recipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
    ): ClairveilEvmPreparedTransfer {
        ensurePrivacyDeployed("transfer preparation")
        val freshNotes = refreshSpentStates(scannedNotes)
        val spendable = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes))
        val plan =
            ClairveilPlanner.planTransfer(
                spendableNotes = spendable,
                recipients =
                listOf(
                    TransferRecipient(
                        address = ShieldedAddressCodec.decode(recipient),
                        assetId = AssetId(config.evm.denom),
                        amount = amount,
                        memo = memo
                    )
                ),
                changeAddress = account.material.shieldedAddress
            )
        return prepareTransferPlan(account, plan, userDisclosureOptions)
    }

    public suspend fun submitPreparedTransfer(
        prepared: ClairveilEvmPreparedTransfer,
        scannedNotes: List<ClairveilEvmRecoveredNote> = emptyList()
    ): ClairveilEvmTransferResult {
        ensurePrivacyDeployed("prepared transfer")
        val tx =
            evmClient.submitTransfer(
                TransferSubmitRequest(
                    payload = prepared.payload,
                    proofBytes = prepared.proofBytes
                )
            )
        val spentNullifiers = prepared.payload.inputs.map { it.nullifier }.toSet()
        return ClairveilEvmTransferResult(
            tx = tx,
            payload = prepared.payload,
            selectedInputCount = prepared.selectedInputCount,
            outputCount = prepared.outputCount,
            changeAmount = prepared.changeAmount,
            recoveredNotes = ClairveilEvmNotes.applySpentNullifiers(scannedNotes, spentNullifiers)
        )
    }

    public suspend fun transfer(
        account: ClairveilEvmAccount,
        recipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions()
    ): ClairveilEvmTransferResult = transfer(
        account = account,
        recipient = ShieldedAddressCodec.decode(recipient),
        amount = amount,
        scannedNotes = scannedNotes,
        memo = memo,
        userDisclosureOptions = userDisclosureOptions,
        autoPlanOptions = autoPlanOptions
    )

    public suspend fun batchTransfer(
        account: ClairveilEvmAccount,
        payments: List<BatchTransferPayment>,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        outputMode: BatchTransferOutputMode = BatchTransferOutputMode.COMPACT,
        paddingCount: Int = 0,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): ClairveilEvmBatchTransferResult {
        ensurePrivacyDeployed("batch transfer")
        requirePrecompileCapability("batch transfer")
        val assetId = payments.firstOrNull()?.assetId
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Batch transfer payments must not be empty")
        val freshNotes = refreshSpentStates(scannedNotes)
        val selected = selectBatchInputs(
            spendable = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes)),
            payments = payments,
            assetId = assetId
        )
        val currentInputs = inputsWithCurrentRoot(selected)
        val plan = core.planBatchTransfer(
            spendableNotes = currentInputs,
            payments = payments,
            material = account.material,
            outputMode = outputMode,
            paddingCount = paddingCount
        )
        val audit = api.getAuditConfig()
        val auditKey = audit.auditMasterPubKeyHex.takeIf { it.isNotBlank() }?.let(Hex::decode)
            ?: throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Chain audit master pubkey is not configured"
            )
        val payload = core.buildBatchTransferPayload(
            plan = plan,
            material = account.material,
            creator = account.accountAddress,
            chainId = config.evm.chainId,
            expiresAtUnix = expiresAtUnix,
            auditKeyId = audit.auditKeyId,
            auditKeyEpoch = audit.auditKeyEpoch,
            auditDisclosureTargetPubKey = auditKey
        )
        val proof = prover.proveBatchTransfer(BatchTransferProverRequest(payload = payload))
        val tx = evmClient.submitBatchTransfer(BatchTransferSubmitRequest(payload = payload, proof = proof))
        val spent = payload.inputs.map { it.nullifier }.toSet()
        return ClairveilEvmBatchTransferResult(
            tx = tx,
            payload = payload,
            selectedInputCount = plan.inputs.size,
            outputCount = plan.outputs.size,
            recoveredNotes = ClairveilEvmNotes.applySpentNullifiers(freshNotes, spent)
        )
    }

    public suspend fun withdraw(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions()
    ): ClairveilEvmWithdrawResult {
        ensurePrivacyDeployed("withdraw")
        val freshNotes = refreshSpentStates(scannedNotes)
        if (autoPlanOptions.enabled) {
            requireAutoSign(autoPlanOptions, "withdraw", "executeWithdrawPlanStep")
            return executePlannedWithdraw(
                account = account,
                transparentRecipient = transparentRecipient,
                amount = amount,
                scannedNotes = freshNotes,
                expiresAtUnix = expiresAtUnix,
                autoPlanOptions = autoPlanOptions
            )
        }
        val selected = ClairveilPlanner.planWithdraw(
            spendableNotes = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes)),
            assetId = AssetId(config.evm.denom),
            amount = amount
        )
        val prepared = prepareDirectWithdraw(account, selected, transparentRecipient, expiresAtUnix)
        return submitPreparedDirectWithdraw(
            prepared = prepared,
            scannedNotes = freshNotes
        )
    }

    public suspend fun prepareDirectWithdraw(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): ClairveilEvmPreparedDirectWithdraw {
        ensurePrivacyDeployed("withdraw preparation")
        val freshNotes = refreshSpentStates(scannedNotes)
        val selected =
            ClairveilPlanner.planWithdraw(
                spendableNotes = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes)),
                assetId = AssetId(config.evm.denom),
                amount = amount
            )
        return prepareDirectWithdraw(account, selected, transparentRecipient, expiresAtUnix)
    }

    public suspend fun submitPreparedDirectWithdraw(
        prepared: ClairveilEvmPreparedDirectWithdraw,
        scannedNotes: List<ClairveilEvmRecoveredNote> = emptyList()
    ): ClairveilEvmWithdrawResult {
        ensurePrivacyDeployed("prepared withdraw")
        val tx =
            evmClient.submitWithdraw(
                WithdrawSubmitRequest(
                    payload = prepared.payload,
                    proofBytes = prepared.proofBytes
                )
            )
        return ClairveilEvmWithdrawResult(
            tx = tx,
            payload = prepared.payload,
            commitment = prepared.commitment,
            recoveredNotes =
            ClairveilEvmNotes.applySpentNullifiers(
                scannedNotes,
                setOf(prepared.payload.input.nullifier)
            )
        )
    }

    public suspend fun prepareWithdrawForRelay(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions()
    ): ClairveilEvmPreparedWithdrawResult {
        ensurePrivacyDeployed("relay withdraw prepare")
        val freshNotes = refreshSpentStates(scannedNotes)
        if (autoPlanOptions.enabled) {
            requireAutoSign(autoPlanOptions, "relay withdraw prepare", "executeRelayWithdrawPlanStep")
            return executePlannedRelayWithdraw(
                account = account,
                transparentRecipient = transparentRecipient,
                amount = amount,
                scannedNotes = freshNotes,
                expiresAtUnix = expiresAtUnix,
                autoPlanOptions = autoPlanOptions
            )
        }
        val selected = ClairveilPlanner.planWithdraw(
            spendableNotes = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes)),
            assetId = AssetId(config.evm.denom),
            amount = amount
        )
        val prepared = prepareWithdrawNote(account, selected, transparentRecipient, expiresAtUnix)
        return ClairveilEvmPreparedWithdrawResult(
            preparedPayload = prepared.preparedPayload,
            payload = prepared.payload,
            commitment = selected.commitment,
            autoPlanSteps = emptyList(),
            recoveredNotes = freshNotes
        )
    }

    public suspend fun submitPreparedWithdrawAsRelayer(payload: PreparedWithdrawPayload, chainNowUnix: Long): TxResult {
        ensurePrivacyDeployed("relay withdraw")
        return evmClient.submitPreparedWithdraw(PreparedWithdrawSubmitRequest(payload, chainNowUnix))
    }

    public suspend fun executeTransferPlanStep(
        account: ClairveilEvmAccount,
        recipient: ShieldedAddress,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = true, autoDummy = true)
    ): ClairveilEvmAutoPlanProgress {
        ensurePrivacyDeployed("transfer plan step")
        val freshNotes = refreshSpentStates(scannedNotes)
        val assetId = AssetId(config.evm.denom)
        val target = TransferRecipient(recipient, assetId, amount, memo)
        var notes = ClairveilEvmNotes.sort(freshNotes)
        val spendable = spendableWithMerkle(notes)

        if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
            if (!autoPlanOptions.autoDummy) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Transfer needs a zero-value helper note. Enable autoDummy or deposit 0${config.evm.denom} first."
                )
            }
            val dummy = deposit(account, BaseUnits.ZERO, memo = "zero helper note", requireTransparentBalance = false)
            val step = ClairveilEvmAutoPlanStep(
                action = ClairveilEvmAutoPlanAction.PREPARE_DUMMY,
                tx = dummy.tx
            )
            notes = rescanPlannedNotes(account, notes, emptySet(), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
            return ClairveilEvmAutoPlanProgress(
                action = step.action,
                step = step,
                recoveredNotes = notes,
                requiresRescan = true
            )
        }

        val plan = ClairveilPlanner.planTransferStep(
            spendableNotes = spendable,
            recipient = target,
            changeAddress = account.material.shieldedAddress
        )
        if (plan.action == TransferPlanAction.FINAL_TRANSFER && !autoPlanOptions.allowFinalAction) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Transfer preparation is no longer required; generate the final proof instead"
            )
        }
        val submitted = submitTransferPlan(
            account = account,
            plan = plan,
            userDisclosureOptions = if (plan.action == TransferPlanAction.FINAL_TRANSFER) {
                userDisclosureOptions
            } else {
                TransferDisclosureOptions.allPrivate()
            }
        )
        val spentNullifiers = submitted.payload.inputs.map { it.nullifier }.toSet()
        val outputCount = plan.recipients.size + if (plan.change != null) 1 else 0
        val step = ClairveilEvmAutoPlanStep(
            action = plan.action.toEvmAction(),
            tx = submitted.tx,
            selectedInputCount = plan.inputs.size,
            outputCount = outputCount,
            selectedInputTotal = plan.selectedInputTotal,
            changeAmount = plan.change?.amount
        )
        notes = rescanPlannedNotes(account, notes, spentNullifiers, autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)

        if (plan.action == TransferPlanAction.FINAL_TRANSFER) {
            val transfer = ClairveilEvmTransferResult(
                tx = submitted.tx,
                payload = submitted.payload,
                selectedInputCount = plan.inputs.size,
                outputCount = outputCount,
                changeAmount = plan.change?.amount,
                autoPlanSteps = listOf(step),
                recoveredNotes = notes
            )
            return ClairveilEvmAutoPlanProgress(
                action = step.action,
                step = step,
                transfer = transfer,
                recoveredNotes = notes
            )
        }

        return ClairveilEvmAutoPlanProgress(
            action = step.action,
            step = step,
            recoveredNotes = notes,
            requiresRescan = true
        )
    }

    public suspend fun executeTransferPlanStep(
        account: ClairveilEvmAccount,
        recipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate(),
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = true, autoDummy = true)
    ): ClairveilEvmAutoPlanProgress = executeTransferPlanStep(
        account = account,
        recipient = ShieldedAddressCodec.decode(recipient),
        amount = amount,
        scannedNotes = scannedNotes,
        memo = memo,
        userDisclosureOptions = userDisclosureOptions,
        autoPlanOptions = autoPlanOptions
    )

    public suspend fun nextTransferPreparationAction(
        account: ClairveilEvmAccount,
        recipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null
    ): ClairveilEvmAutoPlanAction? {
        ensurePrivacyDeployed("transfer preparation planning")
        val assetId = AssetId(config.evm.denom)
        val freshNotes = refreshSpentStates(scannedNotes)
        val spendable = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes))
        if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
            return ClairveilEvmAutoPlanAction.PREPARE_DUMMY
        }
        val plan =
            ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient =
                TransferRecipient(
                    address = ShieldedAddressCodec.decode(recipient),
                    assetId = assetId,
                    amount = amount,
                    memo = memo
                ),
                changeAddress = account.material.shieldedAddress
            )
        return plan.action.toEvmAction().takeUnless {
            it == ClairveilEvmAutoPlanAction.FINAL_TRANSFER
        }
    }

    public suspend fun executeWithdrawPlanStep(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = true, autoDummy = true)
    ): ClairveilEvmAutoPlanProgress {
        ensurePrivacyDeployed("withdraw plan step")
        val freshNotes = refreshSpentStates(scannedNotes)
        val assetId = AssetId(config.evm.denom)
        var notes = ClairveilEvmNotes.sort(freshNotes)
        val spendable = spendableWithMerkle(notes)
        val exact = ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount)
        if (exact != null) {
            if (!autoPlanOptions.allowFinalAction) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Withdraw preparation is no longer required; generate the final proof instead"
                )
            }
            val submitted = submitWithdrawNote(account, exact, transparentRecipient, expiresAtUnix)
            notes = rescanPlannedNotes(account, notes, setOf(submitted.payload.input.nullifier), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
            val step = ClairveilEvmAutoPlanStep(
                action = ClairveilEvmAutoPlanAction.WITHDRAW,
                tx = submitted.tx,
                selectedInputCount = 1,
                outputCount = 0,
                selectedInputTotal = exact.note.amount
            )
            val withdraw = ClairveilEvmWithdrawResult(
                tx = submitted.tx,
                payload = submitted.payload,
                commitment = exact.commitment,
                autoPlanSteps = listOf(step),
                recoveredNotes = notes
            )
            return ClairveilEvmAutoPlanProgress(
                action = step.action,
                step = step,
                withdraw = withdraw,
                recoveredNotes = notes
            )
        }

        return executeWithdrawPreparationStep(
            account = account,
            amount = amount,
            notes = notes,
            spendable = spendable,
            memo = "withdraw exact note",
            autoPlanOptions = autoPlanOptions
        )
    }

    public suspend fun nextWithdrawPreparationAction(
        account: ClairveilEvmAccount,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>
    ): ClairveilEvmAutoPlanAction? {
        ensurePrivacyDeployed("withdraw preparation planning")
        val assetId = AssetId(config.evm.denom)
        val freshNotes = refreshSpentStates(scannedNotes)
        val spendable = spendableWithMerkle(ClairveilEvmNotes.sort(freshNotes))
        if (ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount) != null) {
            return null
        }
        if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
            return ClairveilEvmAutoPlanAction.PREPARE_DUMMY
        }
        val plan =
            ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient =
                TransferRecipient(
                    address = account.material.shieldedAddress,
                    assetId = assetId,
                    amount = amount,
                    memo = "withdraw exact note"
                ),
                changeAddress = account.material.shieldedAddress
            )
        return plan.action.toEvmAction()
    }

    public suspend fun executeRelayWithdrawPlanStep(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L,
        autoPlanOptions: ClairveilEvmAutoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = true, autoDummy = true)
    ): ClairveilEvmAutoPlanProgress {
        ensurePrivacyDeployed("relay withdraw plan step")
        val freshNotes = refreshSpentStates(scannedNotes)
        val assetId = AssetId(config.evm.denom)
        var notes = ClairveilEvmNotes.sort(freshNotes)
        val spendable = spendableWithMerkle(notes)
        val exact = ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount)
        if (exact != null) {
            val prepared = prepareWithdrawNote(account, exact, transparentRecipient, expiresAtUnix)
            val result = ClairveilEvmPreparedWithdrawResult(
                preparedPayload = prepared.preparedPayload,
                payload = prepared.payload,
                commitment = exact.commitment,
                autoPlanSteps = emptyList(),
                recoveredNotes = notes
            )
            return ClairveilEvmAutoPlanProgress(
                action = ClairveilEvmAutoPlanAction.WITHDRAW,
                preparedWithdraw = result,
                recoveredNotes = notes
            )
        }

        return executeWithdrawPreparationStep(
            account = account,
            amount = amount,
            notes = notes,
            spendable = spendable,
            memo = "relay withdraw exact note",
            autoPlanOptions = autoPlanOptions
        )
    }

    public suspend fun loadCapabilities(): ClairveilEvmCapabilities {
        val evmBlock = runCatching { rpc.getBlockNumber() }
        val chainReport = runCatching { api.getChainReport() }
        val report = chainReport.getOrNull()
        val privacyRestAvailable = report?.hasPrivacyRestQueries == true
        val privacyModuleDetected = report?.hasClairveilPrivacyModule == true
        val privacyPrecompileDeployed = report?.hasPrivacyDeploymentSignal == true
        return ClairveilEvmCapabilities(
            evmBlockNumber = evmBlock.getOrNull(),
            evmError = evmBlock.exceptionOrNull()?.message,
            privacyPrecompileDeployed = privacyPrecompileDeployed,
            privacyModuleDetected = privacyModuleDetected,
            privacyRestAvailable = privacyRestAvailable,
            treeStateAvailable = report?.treeState != null,
            auditConfigAvailable = report?.auditConfigJson?.let(::hasAuditMasterPublicKey) == true,
            chainReport = report,
            privacyQueryError = chainReport.exceptionOrNull()?.message
        )
    }

    private suspend fun ensurePrivacyDeployed(operation: String) {
        requirePrecompileCapability(operation)
        if (!config.evm.requirePrivacyDeploymentSignal) return
        val capabilities = loadCapabilities()
        if (!capabilities.privacyPrecompileDeployed) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy $operation is not deployed on this endpoint. " +
                    "No Clairveil module was found in node_info and /clairveil/privacy/v1 queries are unavailable; refusing to use ${config.evm.privacyPrecompileAddress}."
            )
        }
    }

    private fun requirePrecompileCapability(operation: String) {
        val normalized = operation.lowercase()
        val unsupported = when {
            "relay withdraw" in normalized -> !config.evm.precompileCapabilities.relayedWithdrawEnabled
            "withdraw" in normalized -> !config.evm.precompileCapabilities.withdrawEnabled
            "batch transfer" in normalized -> !config.evm.precompileCapabilities.batchTransferEnabled
            "transfer" in normalized -> !config.evm.precompileCapabilities.transferEnabled
            else -> false
        }
        if (unsupported) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Configured Clairveil EVM privacy precompile does not support $operation"
            )
        }
    }

    private suspend fun spendableWithMerkle(scannedNotes: List<ClairveilEvmRecoveredNote>): List<SpendableNote> {
        return scannedNotes
            .filter { it.spendable() && it.note.matchesAssetId(AssetId(config.evm.denom)) }
            .map { note ->
                SpendableNote(
                    note = note.note.withResolvedAssetId(AssetId(config.evm.denom)),
                    commitment = note.commitment,
                    merklePath = merklePath(note.commitment),
                    nullifier = note.nullifier
                )
            }
    }

    private suspend fun inputsWithCurrentRoot(inputs: List<SpendableNote>): List<SpendableNote> {
        if (inputs.isEmpty()) return inputs
        val tree = api.getChainReport().treeState
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Tree state was not available")
        val paths = api.getCommitmentPathsAtRoot(
            commitments = inputs.map { it.commitment },
            root = tree.root,
            snapshotHeight = tree.height
        ).paths.associate { path ->
            path.commitment to MerklePath(
                root = tree.root,
                siblings = path.siblings,
                leafIndex = path.leafIndex,
                pathHelper = path.pathHelper
            )
        }
        return inputs.map { input ->
            input.copy(
                merklePath = paths[input.commitment]
                    ?: throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "CommitmentPathsAtRoot omitted selected input commitment"
                    )
            )
        }
    }

    private fun selectBatchInputs(
        spendable: List<SpendableNote>,
        payments: List<BatchTransferPayment>,
        assetId: AssetId
    ): List<SpendableNote> {
        if (payments.any { it.assetId != assetId }) {
            throw ClairveilException(ClairveilErrorCode.INVALID_AMOUNT, "All batch payments must use the same asset")
        }
        val target = payments.fold(BaseUnits.ZERO) { total, payment -> total + payment.amount }
        var total = BaseUnits.ZERO
        val selected = mutableListOf<SpendableNote>()
        for (note in spendable.filter { it.note.assetId == assetId }.sortedBy { it.note.amount.value }) {
            if (selected.size >= io.clairveil.core.ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS) break
            selected += note
            total += note.note.amount
            if (total >= target) break
        }
        if (total < target) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_AMOUNT,
                "Insufficient verified-unspent shielded notes for batch transfer"
            )
        }
        return selected
    }

    private suspend fun refreshSpentStates(scannedNotes: List<ClairveilEvmRecoveredNote>): List<ClairveilEvmRecoveredNote> {
        return refreshNullifierStatuses(scannedNotes)
    }

    private suspend fun refreshNullifierStatuses(
        notes: List<ClairveilEvmRecoveredNote>
    ): List<ClairveilEvmRecoveredNote> {
        val nullifiers = notes.map { it.nullifier }.distinct()
        if (nullifiers.isEmpty()) return notes
        val eventSpent = notes
            .filter { it.isSpent || it.nullifierStatus == NullifierUsage.SPENT }
            .map { it.nullifier }
            .toSet()
        val queried = queryNullifierStatuses(nullifiers).associateBy { it.nullifier }
        return notes.map { note ->
            val usage = when {
                note.nullifier in eventSpent -> NullifierUsage.SPENT
                else -> queried[note.nullifier]?.usage ?: NullifierUsage.UNKNOWN
            }
            note.copy(
                isSpent = usage == NullifierUsage.SPENT,
                nullifierStatus = usage
            )
        }
    }

    private suspend fun queryNullifierStatuses(nullifiers: List<Bytes32>): List<NullifierStatus> {
        val batch = runCatching { api.checkNullifiers(nullifiers) }.getOrNull()
        if (batch != null) return batch
        return nullifiers.map { nullifier ->
            runCatching { api.isNullifierUsed(nullifier) }
                .map { used ->
                    if (used) {
                        NullifierStatus.spent(nullifier)
                    } else {
                        NullifierStatus.verifiedUnspent(nullifier)
                    }
                }
                .getOrElse { NullifierStatus.unknown(nullifier) }
        }
    }

    private fun requireAutoSign(
        autoPlanOptions: ClairveilEvmAutoPlanOptions,
        operation: String,
        stepApiName: String
    ) {
        if (autoPlanOptions.autoSign) return
        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Auto-plan for $operation was requested with autoSign=false. Use $stepApiName(...) to submit one planned transaction at a time, or set autoSign=true to let this call submit every planner step automatically."
        )
    }

    private suspend fun executeWithdrawPreparationStep(
        account: ClairveilEvmAccount,
        amount: BaseUnits,
        notes: List<ClairveilEvmRecoveredNote>,
        spendable: List<SpendableNote>,
        memo: String,
        autoPlanOptions: ClairveilEvmAutoPlanOptions
    ): ClairveilEvmAutoPlanProgress {
        val assetId = AssetId(config.evm.denom)
        if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
            if (!autoPlanOptions.autoDummy) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_PAYLOAD,
                    "Withdraw needs a zero-value helper note to split a larger note into the exact amount. Enable autoDummy or deposit 0${config.evm.denom} first."
                )
            }
            val dummy = deposit(
                account = account,
                amount = BaseUnits.ZERO,
                memo = "zero helper note",
                requireTransparentBalance = false
            )
            val step = ClairveilEvmAutoPlanStep(
                action = ClairveilEvmAutoPlanAction.PREPARE_DUMMY,
                tx = dummy.tx
            )
            val updatedNotes = rescanPlannedNotes(account, notes, emptySet(), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
            return ClairveilEvmAutoPlanProgress(
                action = step.action,
                step = step,
                recoveredNotes = updatedNotes,
                requiresRescan = true
            )
        }

        val plan = ClairveilPlanner.planTransferStep(
            spendableNotes = spendable,
            recipient = TransferRecipient(
                address = account.material.shieldedAddress,
                assetId = assetId,
                amount = amount,
                memo = memo
            ),
            changeAddress = account.material.shieldedAddress
        )
        val submitted = submitTransferPlan(account, plan)
        val spentNullifiers = submitted.payload.inputs.map { it.nullifier }.toSet()
        val outputCount = plan.recipients.size + if (plan.change != null) 1 else 0
        val step = ClairveilEvmAutoPlanStep(
            action = plan.action.toEvmAction(),
            tx = submitted.tx,
            selectedInputCount = plan.inputs.size,
            outputCount = outputCount,
            selectedInputTotal = plan.selectedInputTotal,
            changeAmount = plan.change?.amount
        )
        val updatedNotes = rescanPlannedNotes(account, notes, spentNullifiers, autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
        return ClairveilEvmAutoPlanProgress(
            action = step.action,
            step = step,
            recoveredNotes = updatedNotes,
            requiresRescan = true
        )
    }

    private suspend fun executePlannedTransfer(
        account: ClairveilEvmAccount,
        recipient: ShieldedAddress,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String?,
        userDisclosureOptions: TransferDisclosureOptions,
        autoPlanOptions: ClairveilEvmAutoPlanOptions
    ): ClairveilEvmTransferResult {
        val assetId = AssetId(config.evm.denom)
        val target = TransferRecipient(recipient, assetId, amount, memo)
        val steps = mutableListOf<ClairveilEvmAutoPlanStep>()
        val seenFingerprints = linkedSetOf<String>()
        var notes = ClairveilEvmNotes.sort(scannedNotes)

        repeat(autoPlanOptions.maxSteps) { stepIndex ->
            val spendable = spendableWithMerkle(notes)
            rememberPlannerFingerprint(seenFingerprints, spendable, assetId, amount, stepIndex + 1)

            if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
                if (!autoPlanOptions.autoDummy) {
                    throw ClairveilException(
                        ClairveilErrorCode.INVALID_PAYLOAD,
                        "Transfer needs a zero-value helper note. Enable autoDummy or deposit 0${config.evm.denom} first."
                    )
                }
                val dummy = deposit(account, BaseUnits.ZERO, memo = "zero helper note", requireTransparentBalance = false)
                steps += ClairveilEvmAutoPlanStep(
                    action = ClairveilEvmAutoPlanAction.PREPARE_DUMMY,
                    tx = dummy.tx
                )
                notes = rescanPlannedNotes(account, notes, emptySet(), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
                return@repeat
            }

            val plan = ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient = target,
                changeAddress = account.material.shieldedAddress
            )
            val submitted = submitTransferPlan(
                account = account,
                plan = plan,
                userDisclosureOptions = if (plan.action == TransferPlanAction.FINAL_TRANSFER) {
                    userDisclosureOptions
                } else {
                    TransferDisclosureOptions.allPrivate()
                }
            )
            val spentNullifiers = submitted.payload.inputs.map { it.nullifier }.toSet()
            val outputCount = plan.recipients.size + if (plan.change != null) 1 else 0
            val action = plan.action.toEvmAction()
            steps += ClairveilEvmAutoPlanStep(
                action = action,
                tx = submitted.tx,
                selectedInputCount = plan.inputs.size,
                outputCount = outputCount,
                selectedInputTotal = plan.selectedInputTotal,
                changeAmount = plan.change?.amount
            )
            notes = rescanPlannedNotes(account, notes, spentNullifiers, autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)

            if (plan.action == TransferPlanAction.FINAL_TRANSFER) {
                return ClairveilEvmTransferResult(
                    tx = submitted.tx,
                    payload = submitted.payload,
                    selectedInputCount = plan.inputs.size,
                    outputCount = outputCount,
                    changeAmount = plan.change?.amount,
                    autoPlanSteps = steps.toList(),
                    recoveredNotes = notes
                )
            }
        }

        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Transfer planner exceeded ${autoPlanOptions.maxSteps} steps without reaching a final transfer. Scan notes and retry."
        )
    }

    private suspend fun executePlannedWithdraw(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long,
        autoPlanOptions: ClairveilEvmAutoPlanOptions
    ): ClairveilEvmWithdrawResult {
        val assetId = AssetId(config.evm.denom)
        val steps = mutableListOf<ClairveilEvmAutoPlanStep>()
        val seenFingerprints = linkedSetOf<String>()
        var notes = ClairveilEvmNotes.sort(scannedNotes)

        repeat(autoPlanOptions.maxSteps) { stepIndex ->
            val spendable = spendableWithMerkle(notes)
            rememberPlannerFingerprint(seenFingerprints, spendable, assetId, amount, stepIndex + 1)

            val exact = ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount)
            if (exact != null) {
                val submitted = submitWithdrawNote(account, exact, transparentRecipient, expiresAtUnix)
                notes = rescanPlannedNotes(account, notes, setOf(submitted.payload.input.nullifier), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
                steps += ClairveilEvmAutoPlanStep(
                    action = ClairveilEvmAutoPlanAction.WITHDRAW,
                    tx = submitted.tx,
                    selectedInputCount = 1,
                    outputCount = 0,
                    selectedInputTotal = exact.note.amount
                )
                return ClairveilEvmWithdrawResult(
                    tx = submitted.tx,
                    payload = submitted.payload,
                    commitment = exact.commitment,
                    autoPlanSteps = steps.toList(),
                    recoveredNotes = notes
                )
            }

            if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
                if (!autoPlanOptions.autoDummy) {
                    throw ClairveilException(
                        ClairveilErrorCode.INVALID_PAYLOAD,
                        "Withdraw needs a zero-value helper note to split a larger note into the exact amount. Enable autoDummy or deposit 0${config.evm.denom} first."
                    )
                }
                val dummy = deposit(account, BaseUnits.ZERO, memo = "zero helper note", requireTransparentBalance = false)
                steps += ClairveilEvmAutoPlanStep(
                    action = ClairveilEvmAutoPlanAction.PREPARE_DUMMY,
                    tx = dummy.tx
                )
                notes = rescanPlannedNotes(account, notes, emptySet(), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
                return@repeat
            }

            val plan = ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient = TransferRecipient(
                    address = account.material.shieldedAddress,
                    assetId = assetId,
                    amount = amount,
                    memo = "withdraw exact note"
                ),
                changeAddress = account.material.shieldedAddress
            )
            val submitted = submitTransferPlan(account, plan)
            val spentNullifiers = submitted.payload.inputs.map { it.nullifier }.toSet()
            val outputCount = plan.recipients.size + if (plan.change != null) 1 else 0
            steps += ClairveilEvmAutoPlanStep(
                action = plan.action.toEvmAction(),
                tx = submitted.tx,
                selectedInputCount = plan.inputs.size,
                outputCount = outputCount,
                selectedInputTotal = plan.selectedInputTotal,
                changeAmount = plan.change?.amount
            )
            notes = rescanPlannedNotes(account, notes, spentNullifiers, autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
        }

        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Withdraw planner exceeded ${autoPlanOptions.maxSteps} steps without creating an exact note. Scan notes and retry."
        )
    }

    private suspend fun executePlannedRelayWithdraw(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long,
        autoPlanOptions: ClairveilEvmAutoPlanOptions
    ): ClairveilEvmPreparedWithdrawResult {
        val assetId = AssetId(config.evm.denom)
        val steps = mutableListOf<ClairveilEvmAutoPlanStep>()
        val seenFingerprints = linkedSetOf<String>()
        var notes = ClairveilEvmNotes.sort(scannedNotes)

        repeat(autoPlanOptions.maxSteps) { stepIndex ->
            val spendable = spendableWithMerkle(notes)
            rememberPlannerFingerprint(seenFingerprints, spendable, assetId, amount, stepIndex + 1)

            val exact = ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount)
            if (exact != null) {
                val prepared = prepareWithdrawNote(account, exact, transparentRecipient, expiresAtUnix)
                return ClairveilEvmPreparedWithdrawResult(
                    preparedPayload = prepared.preparedPayload,
                    payload = prepared.payload,
                    commitment = exact.commitment,
                    autoPlanSteps = steps.toList(),
                    recoveredNotes = notes
                )
            }

            if (ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
                if (!autoPlanOptions.autoDummy) {
                    throw ClairveilException(
                        ClairveilErrorCode.INVALID_PAYLOAD,
                        "Relay withdraw needs a zero-value helper note to split a larger note into the exact amount. Enable autoDummy or deposit 0${config.evm.denom} first."
                    )
                }
                val dummy = deposit(
                    account = account,
                    amount = BaseUnits.ZERO,
                    memo = "zero helper note",
                    requireTransparentBalance = false
                )
                steps += ClairveilEvmAutoPlanStep(
                    action = ClairveilEvmAutoPlanAction.PREPARE_DUMMY,
                    tx = dummy.tx
                )
                notes = rescanPlannedNotes(account, notes, emptySet(), autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
                return@repeat
            }

            val plan = ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient = TransferRecipient(
                    address = account.material.shieldedAddress,
                    assetId = assetId,
                    amount = amount,
                    memo = "relay withdraw exact note"
                ),
                changeAddress = account.material.shieldedAddress
            )
            val submitted = submitTransferPlan(account, plan)
            val spentNullifiers = submitted.payload.inputs.map { it.nullifier }.toSet()
            val outputCount = plan.recipients.size + if (plan.change != null) 1 else 0
            steps += ClairveilEvmAutoPlanStep(
                action = plan.action.toEvmAction(),
                tx = submitted.tx,
                selectedInputCount = plan.inputs.size,
                outputCount = outputCount,
                selectedInputTotal = plan.selectedInputTotal,
                changeAmount = plan.change?.amount
            )
            notes = rescanPlannedNotes(account, notes, spentNullifiers, autoPlanOptions.scanRequest, autoPlanOptions.rescanAfterStep)
        }

        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Relay withdraw planner exceeded ${autoPlanOptions.maxSteps} steps without creating an exact note. Scan notes and retry."
        )
    }

    private suspend fun submitTransferPlan(
        account: ClairveilEvmAccount,
        plan: TransferPlan,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
    ): SubmittedTransfer {
        val prepared = prepareTransferPlan(account, plan, userDisclosureOptions)
        val tx =
            evmClient.submitTransfer(
                TransferSubmitRequest(
                    payload = prepared.payload,
                    proofBytes = prepared.proofBytes
                )
            )
        return SubmittedTransfer(tx = tx, payload = prepared.payload)
    }

    private suspend fun prepareTransferPlan(
        account: ClairveilEvmAccount,
        plan: TransferPlan,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
    ): ClairveilEvmPreparedTransfer {
        val currentPlan = plan.copy(inputs = inputsWithCurrentRoot(plan.inputs))
        val outputNotes = (currentPlan.recipients + listOfNotNull(currentPlan.change)).map {
            core.createNote(it.assetId, it.amount, it.address, it.memo)
        }
        val payload = core.buildTransferPayload(
            inputs = currentPlan.inputs,
            outputNotes = outputNotes,
            material = account.material,
            root = currentPlan.inputs.first().merklePath.root,
            creator = account.accountAddress,
            chainId = config.evm.chainId,
            assetDenom = config.evm.denom,
            auditDisclosureTargetPubKey = auditMasterPublicKey(),
            userDisclosureOptions = userDisclosureOptions,
            includeSelfViewDisclosure = config.evm.precompileCapabilities.selfViewDisclosureEnabled
        )
        val proof = runCatching {
            prover.proveTransfer(TransferProverRequest(payload = payload.forTransferProver()))
        }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Clairveil EVM privacy transfer proof generation failed. Check proverEndpoint and run clairveil-proverd with join-split artifacts: ${error.message}",
                error
            )
        }
        return ClairveilEvmPreparedTransfer(
            payload = payload,
            proofBytes = proof.proofBytes,
            selectedInputCount = plan.inputs.size,
            outputCount = plan.recipients.size + if (plan.change != null) 1 else 0,
            changeAmount = plan.change?.amount
        )
    }

    private suspend fun submitWithdrawNote(
        account: ClairveilEvmAccount,
        selected: SpendableNote,
        transparentRecipient: String,
        expiresAtUnix: Long
    ): SubmittedWithdraw {
        val prepared = prepareDirectWithdraw(account, selected, transparentRecipient, expiresAtUnix)
        val tx =
            evmClient.submitWithdraw(
                WithdrawSubmitRequest(
                    payload = prepared.payload,
                    proofBytes = prepared.proofBytes
                )
            )
        return SubmittedWithdraw(tx = tx, payload = prepared.payload)
    }

    private suspend fun prepareDirectWithdraw(
        account: ClairveilEvmAccount,
        selected: SpendableNote,
        transparentRecipient: String,
        expiresAtUnix: Long
    ): ClairveilEvmPreparedDirectWithdraw {
        val currentSelected = inputsWithCurrentRoot(listOf(selected)).single()
        val payload = core.buildWithdrawPayload(
            input = currentSelected,
            material = account.material,
            root = currentSelected.merklePath.root,
            transparentRecipient = transparentRecipient.normalizeTransparentRecipient(config.evm.accountPrefix),
            chainId = config.evm.chainId,
            expiresAtUnix = expiresAtUnix
        )
        val proof = runCatching {
            prover.proveWithdraw(WithdrawProverRequest(payload = payload.forWithdrawProver()))
        }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Clairveil EVM privacy withdraw proof generation failed. Check proverEndpoint and run clairveil-proverd with spend artifacts: ${error.message}",
                error
            )
        }
        return ClairveilEvmPreparedDirectWithdraw(
            payload = payload,
            proofBytes = proof.proofBytes,
            commitment = selected.commitment
        )
    }

    private suspend fun prepareWithdrawNote(
        account: ClairveilEvmAccount,
        selected: SpendableNote,
        transparentRecipient: String,
        expiresAtUnix: Long
    ): PreparedWithdraw {
        val currentSelected = inputsWithCurrentRoot(listOf(selected)).single()
        val payload = core.buildWithdrawPayload(
            input = currentSelected,
            material = account.material,
            root = currentSelected.merklePath.root,
            transparentRecipient = transparentRecipient.normalizeTransparentRecipient(config.evm.accountPrefix),
            chainId = config.evm.chainId,
            expiresAtUnix = expiresAtUnix
        )
        val proof = runCatching {
            prover.proveWithdraw(WithdrawProverRequest(payload = payload.forWithdrawProver()))
        }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Clairveil EVM privacy relay withdraw proof generation failed. Check proverEndpoint and run clairveil-proverd with spend artifacts: ${error.message}",
                error
            )
        }
        return PreparedWithdraw(
            payload = payload,
            preparedPayload = PreparedWithdrawPayload.fromWithdrawPayload(payload, proof.proofBytes)
        )
    }

    private fun TransferPayload.forTransferProver(): TransferPayload {
        val proverPrefix = config.evm.transferProverAccountPrefix?.trim().orEmpty()
        if (proverPrefix.isBlank() || proverPrefix == config.evm.accountPrefix) return this
        val creatorBytes = Bech32.decode(creator).second
        return copy(creator = Bech32.encode(proverPrefix, creatorBytes))
    }

    private fun WithdrawPayload.forWithdrawProver(): WithdrawPayload {
        val proverPrefix = config.evm.withdrawProverAccountPrefix?.trim().orEmpty()
        if (proverPrefix.isBlank() || proverPrefix == config.evm.accountPrefix) return this
        val recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(this)
        return copy(
            transparentRecipient = Bech32.encode(proverPrefix, recipientBytes),
            recipientBytes = recipientBytes
        )
    }

    private suspend fun rescanPlannedNotes(
        account: ClairveilEvmAccount,
        currentNotes: List<ClairveilEvmRecoveredNote>,
        spentNullifiers: Set<Bytes32>,
        request: ClairveilEvmScanRequest,
        enabled: Boolean
    ): List<ClairveilEvmRecoveredNote> {
        val marked = ClairveilEvmNotes.applySpentNullifiers(currentNotes, spentNullifiers)
        if (!enabled) return marked
        val scan = scanNotes(account, request)
        return ClairveilEvmNotes.applySpentNullifiers(ClairveilEvmNotes.merge(marked, scan), spentNullifiers)
    }

    private fun rememberPlannerFingerprint(
        seen: MutableSet<String>,
        spendable: List<SpendableNote>,
        assetId: AssetId,
        amount: BaseUnits,
        step: Int
    ) {
        val fingerprint = buildString {
            append(assetId.value)
            append('|')
            append(amount.value)
            spendable
                .filter { it.note.assetId == assetId }
                .sortedWith(compareBy<SpendableNote> { it.note.amount.value }.thenBy { it.commitment.toHex() })
                .forEach { note ->
                    append('|')
                    append(note.commitment.toHex())
                    append(':')
                    append(note.note.amount.value)
                }
        }
        if (!seen.add(fingerprint)) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Privacy planner state repeated at step $step. The previous preparation transaction did not produce a newly scannable note; scan from block 0 and retry."
            )
        }
    }

    private fun TransferPlanAction.toEvmAction(): ClairveilEvmAutoPlanAction =
        when (this) {
            TransferPlanAction.PREPARE_DUMMY -> ClairveilEvmAutoPlanAction.PREPARE_DUMMY
            TransferPlanAction.SELF_MERGE -> ClairveilEvmAutoPlanAction.SELF_MERGE
            TransferPlanAction.FINAL_TRANSFER -> ClairveilEvmAutoPlanAction.FINAL_TRANSFER
        }

    private data class SubmittedTransfer(
        val tx: io.clairveil.core.TxResult,
        val payload: io.clairveil.core.TransferPayload
    )

    private data class SubmittedWithdraw(
        val tx: io.clairveil.core.TxResult,
        val payload: io.clairveil.core.WithdrawPayload
    )

    private data class PreparedWithdraw(
        val payload: io.clairveil.core.WithdrawPayload,
        val preparedPayload: PreparedWithdrawPayload
    )

    private suspend fun merklePath(commitment: Bytes32): MerklePath =
        runCatching { api.getMerklePath(commitment) }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy transfer/withdraw requires merkle_path query support; REST endpoint failed for ${commitment.toHex(prefix = true)}: ${error.message}",
                error
            )
        }

    private suspend fun auditMasterPublicKey(): ByteArray {
        val report = runCatching { api.getChainReport() }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy transfer requires audit_config query support; REST endpoint failed: ${error.message}",
                error
            )
        }
        val auditJson = report.auditConfigJson
            ?: throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy transfer requires audit_config query support, but the endpoint returned no audit config"
            )
        val hex = JSONObject(auditJson).optString("audit_master_pubkey_hex", "")
        if (hex.isBlank()) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Clairveil EVM privacy audit_config is missing audit_master_pubkey_hex"
            )
        }
        return Hex.decode(hex)
    }

    private fun hasAuditMasterPublicKey(auditJson: String): Boolean =
        runCatching { JSONObject(auditJson).optString("audit_master_pubkey_hex", "").isNotBlank() }.getOrDefault(false)

    private fun String.normalizeTransparentRecipient(prefix: String): String {
        val trimmed = trim()
        if (!trimmed.startsWith("0x", ignoreCase = true)) return trimmed
        return ClairveilEvmAccounts.accountAddressFromEvmAddress(trimmed, prefix)
    }
}
