package io.clairveil.cosmos

import io.clairveil.core.AssetId
import io.clairveil.core.AssetRegistryLookup
import io.clairveil.core.AuditConfig
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferOutputMode
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.BatchTransferSubmitRequest
import io.clairveil.core.Bytes32
import io.clairveil.core.CircuitConfig
import io.clairveil.core.ClairveilChainConfig
import io.clairveil.core.ClairveilChainGateway
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilEventDecryptor
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilRelayedWithdrawGateway
import io.clairveil.core.CommitmentInfo
import io.clairveil.core.CommitmentPathsAtRoot
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.DisclosureConfig
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NoteScanResult
import io.clairveil.core.NullifierStatus
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PreparedWithdrawSubmitRequest
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.PrivacyScanCursorV1
import io.clairveil.core.PrivacyScanPageAccumulator
import io.clairveil.core.PrivacyScanPageV2
import io.clairveil.core.PrivacyScanValidationStateV2
import io.clairveil.core.ReserveState
import io.clairveil.core.RootSeed
import io.clairveil.core.ScanCursor
import io.clairveil.core.ScanEventsPage
import io.clairveil.core.ScanPage
import io.clairveil.core.ShieldedAddress
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosureOptions
import io.clairveil.core.TransferRecipient
import io.clairveil.core.TransferSubmitRequest
import io.clairveil.core.TreeState
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawSubmitRequest
import io.clairveil.core.asValidatedAfter
import io.clairveil.core.requireRelayChainNowUnix
import io.clairveil.core.toScanPage
import io.clairveil.core.withResolvedAssetId
import io.clairveil.prover.BatchTransferProverRequest
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.DepositProverRequest
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.UnsupportedClairveilProverClient
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.NoteReservationBatch
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.ClairveilNoteStoreScanCommit
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote

public class ClairveilCosmosClient(
    public val config: ClairveilCosmosConfig,
    private val api: ClairveilCosmosApi,
    private val signer: CosmosClairveilSigner,
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
    private val reservationManager: ClairveilNoteReservationManager? = null,
    private val txEncoder: CosmosTxEncoder = ProtobufCosmosTxEncoder(),
    private val core: ClairveilCore = ClairveilCore()
) : ClairveilChainGateway, ClairveilRelayedWithdrawGateway {
    private val txBuilder = CosmosClairveilTxBuilder(config)
    private val eventDecryptor = ClairveilEventDecryptor(core)

    public companion object {
        private const val DEFAULT_SCAN_PAGE_LIMIT = 200
        private const val DEFAULT_SCAN_MAX_PAGES = 1_000
        private const val DEFAULT_PRIVACY_SCAN_MAX_BYTES = 4L * 1024L * 1024L
        private const val MAX_AUTO_PLAN_STEPS = 6
        private val DEFAULT_SCAN_EVENT_TYPES = listOf("deposit", "shielded_transfer", "withdraw")
        private val DEFAULT_PRIVACY_SCAN_EVENT_TYPES = listOf("deposit", "shielded_transfer", "batch_transfer", "withdraw")

        public fun create(
            config: ClairveilCosmosConfig,
            signer: CosmosClairveilSigner,
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
            reservationManager: ClairveilNoteReservationManager? = null,
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config),
            txEncoder: CosmosTxEncoder = ProtobufCosmosTxEncoder()
        ): ClairveilCosmosClient = ClairveilCosmosClient(
            config = config,
            api = api,
            signer = signer,
            prover = prover,
            noteStore = noteStore,
            reservationManager = reservationManager,
            txEncoder = txEncoder
        )
    }

    public fun deriveAccount(rootSeed: RootSeed): PrivacyMaterial =
        core.derivePrivacyMaterial(rootSeed, addressPrefix = config.shieldedAddressPrefix, context = config.chainId)

    public suspend fun scanNotes(material: PrivacyMaterial): NoteScanResult {
        return runCatching {
            scanNotesWithPrivacyScan(material)
        }.recoverCatching { error ->
            if (error.shouldFallbackFromPrivacyScan()) {
                scanNotesWithLegacyEvents(material)
            } else {
                throw error
            }
        }.getOrThrow()
    }

    private suspend fun scanNotesWithPrivacyScan(material: PrivacyMaterial): NoteScanResult {
        var cursor = noteStore.getPrivacyScanCursor(config.chainId) ?: PrivacyScanCursorV1(
            chainId = config.chainId,
            outputLimit = DEFAULT_SCAN_PAGE_LIMIT,
            eventLimit = DEFAULT_SCAN_PAGE_LIMIT,
            maxEncodedBytes = DEFAULT_PRIVACY_SCAN_MAX_BYTES,
            eventTypes = DEFAULT_PRIVACY_SCAN_EVENT_TYPES
        )
        val recovered = mutableListOf<io.clairveil.core.RecoveredNote>()
        val spent = LinkedHashSet<Bytes32>()
        var latest = 0L

        val validationState = noteStore.getPrivacyScanValidationState(config.chainId)
            ?.let(PrivacyScanValidationStateV2::restore)
            ?: PrivacyScanValidationStateV2()
        val scanAccumulator = PrivacyScanPageAccumulator()
        repeat(DEFAULT_SCAN_MAX_PAGES) {
            val page = scanPrivacy(cursor).asValidatedAfter(cursor, validationState)
            val scanPage = scanAccumulator.accept(page)
            val scan = eventDecryptor.decrypt(scanPage.events, material)
            recovered += scan.recoveredNotes
            spent += scan.spentNullifiers
            latest = maxOf(latest, scan.latestHeightOrBlock)

            val stored = scan.recoveredNotes.map { note ->
                note.toStoredNote(material)
            }

            val next = page.nextCursor
            noteStore.commitScan(
                ClairveilNoteStoreScanCommit(
                    chainId = config.chainId,
                    notes = stored,
                    nullifierStatuses = nullifierStatusesFor(stored, spent.toList()),
                    spentNullifiers = spent.toList(),
                    privacyScanCursor = next,
                    privacyScanValidationState = validationState.snapshot()
                )
            )
            reconcileSpentReservations()
            if (!page.hasMore) return NoteScanResult(recovered, spent.toList(), latest)
            if (!next.advancesFrom(cursor)) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_CURSOR,
                    "Privacy scan v2 cursor did not advance at height ${cursor.height}, " +
                        "global sequence ${cursor.globalSequence}, output index ${cursor.outputIndex}"
                )
            }
            cursor = next
        }

        throw ClairveilException(
            ClairveilErrorCode.QUERY_UNAVAILABLE,
            "Privacy note scan v2 exceeded $DEFAULT_SCAN_MAX_PAGES pages; resume with the stored scan cursor."
        )
    }

    private suspend fun scanNotesWithLegacyEvents(material: PrivacyMaterial): NoteScanResult {
        var cursor = noteStore.getCursor(config.chainId) ?: ScanCursor(
            chainId = config.chainId,
            limit = DEFAULT_SCAN_PAGE_LIMIT,
            eventTypes = DEFAULT_SCAN_EVENT_TYPES
        )
        val recovered = mutableListOf<io.clairveil.core.RecoveredNote>()
        val spent = LinkedHashSet<Bytes32>()
        var latest = 0L

        repeat(DEFAULT_SCAN_MAX_PAGES) {
            val page = scanEvents(cursor)
            val scan = eventDecryptor.decrypt(page.events, material)
            recovered += scan.recoveredNotes
            spent += scan.spentNullifiers
            latest = maxOf(latest, scan.latestHeightOrBlock)

            val stored = scan.recoveredNotes.map { note ->
                note.toStoredNote(material)
            }

            val next = page.nextCursor
            noteStore.commitScan(
                ClairveilNoteStoreScanCommit(
                    chainId = config.chainId,
                    notes = stored,
                    nullifierStatuses = nullifierStatusesFor(stored, spent.toList()),
                    spentNullifiers = spent.toList(),
                    legacyCursor = next
                )
            )
            reconcileSpentReservations()
            if (next == null) return NoteScanResult(recovered, spent.toList(), latest)
            if (!page.hasMore) return NoteScanResult(recovered, spent.toList(), latest)
            if (!next.advancesFrom(cursor)) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_CURSOR,
                    "Privacy scan cursor did not advance at height ${cursor.heightOrBlock}, sequence ${cursor.sequence}"
                )
            }
            cursor = next
        }

        throw ClairveilException(
            ClairveilErrorCode.QUERY_UNAVAILABLE,
            "Privacy note scan exceeded $DEFAULT_SCAN_MAX_PAGES pages; resume with the stored scan cursor."
        )
    }

    public suspend fun deposit(
        amount: String,
        material: PrivacyMaterial,
        memo: String? = null
    ): TxResult {
        val baseUnits = CosmosAmountParser.parseAmount(amount, config)
        return deposit(baseUnits, material, memo)
    }

    public suspend fun deposit(
        amount: BaseUnits,
        material: PrivacyMaterial,
        memo: String? = null
    ): TxResult {
        val note = core.createNote(
            assetId = AssetId(config.denom),
            amount = amount,
            recipient = material.shieldedAddress,
            memo = memo
        )
        val request = buildDepositRequest(note)
        return submitDeposit(request)
    }

    public suspend fun transfer(
        material: PrivacyMaterial,
        recipients: List<TransferRecipient>,
        changeAddress: ShieldedAddress = material.shieldedAddress,
        userDisclosureOptions: TransferDisclosureOptions = TransferDisclosureOptions.allPrivate()
    ): TxResult {
        val assetId = recipients.firstOrNull()?.assetId
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Transfer recipients must not be empty")
        if (recipients.size != 1) {
            val plan = io.clairveil.core.ClairveilPlanner.planTransfer(
                spendableNotes = listSpendableWithMerkle(assetId),
                recipients = recipients,
                changeAddress = changeAddress
            )
            return submitTransferPlan(material, plan, userDisclosureOptions)
        }

        val recipient = recipients.single()
        repeat(MAX_AUTO_PLAN_STEPS) {
            val spendable = listSpendableWithMerkle(assetId)
            if (io.clairveil.core.ClairveilPlanner.needsZeroDummy(spendable, assetId, recipient.amount)) {
                deposit(BaseUnits.ZERO, material, memo = "zero helper note")
                scanNotes(material)
                return@repeat
            }
            val plan = io.clairveil.core.ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient = recipient,
                changeAddress = changeAddress
            )
            val tx = submitTransferPlan(
                material = material,
                plan = plan,
                userDisclosureOptions = if (plan.action == io.clairveil.core.TransferPlanAction.FINAL_TRANSFER) {
                    userDisclosureOptions
                } else {
                    TransferDisclosureOptions.allPrivate()
                }
            )
            scanNotes(material)
            if (plan.action == io.clairveil.core.TransferPlanAction.FINAL_TRANSFER) return tx
        }
        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Transfer planner exceeded $MAX_AUTO_PLAN_STEPS steps. Scan notes and retry."
        )
    }

    private suspend fun submitTransferPlan(
        material: PrivacyMaterial,
        plan: io.clairveil.core.TransferPlan,
        userDisclosureOptions: TransferDisclosureOptions
    ): TxResult {
        val currentPlan = plan.copy(inputs = inputsWithCurrentRoot(plan.inputs))
        var reservationBatch = prepareReservationBatch(
            plan = currentPlan,
            kind = ClairveilNoteReservationManager.KIND_TRANSFER
        )
        var proofReady = false
        var broadcastStarted = false
        try {
            val outputNotes = (currentPlan.recipients + listOfNotNull(currentPlan.change)).map {
                core.createNote(it.assetId, it.amount, it.address, it.memo)
            }
            val root = currentPlan.inputs.first().merklePath.root
            val creator = signer.address(config.accountPrefix)
            val payload = core.buildTransferPayload(
                inputs = currentPlan.inputs,
                outputNotes = outputNotes,
                material = material,
                root = root,
                creator = creator,
                chainId = config.chainId,
                assetDenom = config.denom,
                auditDisclosureTargetPubKey = getAuditDisclosureTargetPubKey(),
                userDisclosureOptions = userDisclosureOptions
            )
            val proof = prover.proveTransfer(TransferProverRequest(payload = payload))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash().toHex())
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "cosmos_transfer")
            broadcastStarted = true
            val tx = submitTransfer(TransferSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
            markSubmitted(reservationBatch, tx.txHash)
            return tx
        } catch (error: Throwable) {
            handleReservationFailure(reservationBatch, proofReady, broadcastStarted, error)
            throw error
        }
    }

    public suspend fun batchTransfer(
        material: PrivacyMaterial,
        payments: List<BatchTransferPayment>,
        outputMode: BatchTransferOutputMode = BatchTransferOutputMode.COMPACT,
        paddingCount: Int = 0,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): TxResult {
        val assetId = payments.firstOrNull()?.assetId
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Batch transfer payments must not be empty")
        val spendable = selectBatchInputs(listSpendableWithMerkle(assetId), payments)
        var plan = core.planBatchTransfer(
            spendableNotes = spendable,
            payments = payments,
            material = material,
            outputMode = outputMode,
            paddingCount = paddingCount
        )
        plan = plan.copy(inputs = inputsWithCurrentRoot(plan.inputs))
        var reservationBatch = prepareReservationBatch(
            inputs = plan.inputs,
            kind = ClairveilNoteReservationManager.KIND_BATCH_TRANSFER
        )
        var proofReady = false
        var broadcastStarted = false
        try {
            val audit = getAuditConfig()
            val payload = core.buildBatchTransferPayload(
                plan = plan,
                material = material,
                creator = signer.address(config.accountPrefix),
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix,
                auditKeyId = audit.auditKeyId,
                auditKeyEpoch = audit.auditKeyEpoch,
                auditDisclosureTargetPubKey = audit.auditMasterPubKeyHex
                    .takeIf { it.isNotBlank() }
                    ?.let(Hex::decode)
                    ?: throw ClairveilException(
                        ClairveilErrorCode.MALFORMED_RESPONSE,
                        "Chain audit master pubkey is not configured"
                    )
            )
            val proof = prover.proveBatchTransfer(BatchTransferProverRequest(payload = payload))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash)
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "cosmos_batch_transfer")
            broadcastStarted = true
            val tx = submitBatchTransfer(BatchTransferSubmitRequest(payload = payload, proof = proof))
            markSubmitted(reservationBatch, tx.txHash)
            return tx
        } catch (error: Throwable) {
            handleReservationFailure(reservationBatch, proofReady, broadcastStarted, error)
            throw error
        }
    }

    public suspend fun withdraw(
        amount: String,
        transparentRecipient: String,
        material: PrivacyMaterial
    ): TxResult {
        return withdraw(
            amount = CosmosAmountParser.parseAmount(amount, config),
            transparentRecipient = transparentRecipient,
            material = material
        )
    }

    public suspend fun withdraw(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial
    ): TxResult {
        val assetId = AssetId(config.denom)
        repeat(MAX_AUTO_PLAN_STEPS) {
            val spendable = listSpendableWithMerkle(assetId)
            val exact = io.clairveil.core.ClairveilPlanner.findExactWithdrawNote(spendable, assetId, amount)
            if (exact != null) return submitWithdrawNote(exact, transparentRecipient, material)
            if (io.clairveil.core.ClairveilPlanner.needsZeroDummy(spendable, assetId, amount)) {
                deposit(BaseUnits.ZERO, material, memo = "zero helper note")
                scanNotes(material)
                return@repeat
            }
            val plan = io.clairveil.core.ClairveilPlanner.planTransferStep(
                spendableNotes = spendable,
                recipient = TransferRecipient(
                    address = material.shieldedAddress,
                    assetId = assetId,
                    amount = amount,
                    memo = "withdraw exact note"
                ),
                changeAddress = material.shieldedAddress
            )
            submitTransferPlan(material, plan, TransferDisclosureOptions.allPrivate())
            scanNotes(material)
        }
        throw ClairveilException(
            ClairveilErrorCode.INVALID_PAYLOAD,
            "Withdraw planner exceeded $MAX_AUTO_PLAN_STEPS steps. Scan notes and retry."
        )
    }

    private suspend fun submitWithdrawNote(
        input: SpendableNote,
        transparentRecipient: String,
        material: PrivacyMaterial
    ): TxResult {
        val currentInput = inputsWithCurrentRoot(listOf(input)).single()
        var reservationBatch = prepareReservationBatch(
            inputs = listOf(currentInput),
            kind = ClairveilNoteReservationManager.KIND_WITHDRAW
        )
        var proofReady = false
        var broadcastStarted = false
        try {
            val expiresAtUnix = (System.currentTimeMillis() / 1_000L) + 600L
            val payload = core.buildWithdrawPayload(
                input = currentInput,
                material = material,
                root = currentInput.merklePath.root,
                transparentRecipient = transparentRecipient,
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix
            )
            val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash().toHex())
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "cosmos_withdraw")
            broadcastStarted = true
            val tx = submitWithdraw(WithdrawSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
            markSubmitted(reservationBatch, tx.txHash)
            return tx
        } catch (error: Throwable) {
            handleReservationFailure(reservationBatch, proofReady, broadcastStarted, error)
            throw error
        }
    }

    public suspend fun prepareWithdrawForRelay(
        amount: String,
        transparentRecipient: String,
        material: PrivacyMaterial,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): PreparedWithdrawPayload {
        return prepareWithdrawForRelay(
            amount = CosmosAmountParser.parseAmount(amount, config),
            transparentRecipient = transparentRecipient,
            material = material,
            expiresAtUnix = expiresAtUnix
        )
    }

    override suspend fun prepareWithdrawForRelay(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial,
        expiresAtUnix: Long
    ): PreparedWithdrawPayload {
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = inputsWithCurrentRoot(
            listOf(io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount))
        ).single()
        var reservationBatch = prepareReservationBatch(
            inputs = listOf(input),
            kind = ClairveilNoteReservationManager.KIND_RELAY_WITHDRAW
        )
        var proofReady = false
        try {
            val payload = core.buildWithdrawPayload(
                input = input,
                material = material,
                root = input.merklePath.root,
                transparentRecipient = transparentRecipient,
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix
            )
            val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload))
            val prepared = PreparedWithdrawPayload.fromWithdrawPayload(payload, proof.proofBytes)
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, prepared.payloadHash)
            proofReady = true
            recordRelayHandoff(reservationBatch, prepared.payloadHash)
            return prepared
        } catch (error: Throwable) {
            handleReservationFailure(reservationBatch, proofReady, broadcastStarted = false, error = error)
            throw error
        }
    }

    override suspend fun getConfig(): ClairveilChainConfig = ClairveilChainConfig(
        chainId = config.chainId,
        displayName = config.chainId,
        shieldedAddressPrefix = config.shieldedAddressPrefix
    )

    override suspend fun getTreeState(): TreeState {
        return api.getChainReport().treeState
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Tree state was not available")
    }

    override suspend fun getMerklePath(commitment: io.clairveil.core.Bytes32): MerklePath =
        api.getMerklePath(commitment)

    override suspend fun isNullifierUsed(nullifier: io.clairveil.core.Bytes32): Boolean =
        api.isNullifierUsed(nullifier)

    override suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo =
        api.getCommitmentInfo(commitment)

    override suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> =
        api.checkNullifiers(nullifiers)

    override suspend fun getAuditConfig(): AuditConfig =
        api.getAuditConfig()

    override suspend fun getDisclosureConfig(): DisclosureConfig =
        api.getDisclosureConfig()

    override suspend fun getCircuitConfig(): CircuitConfig =
        api.getCircuitConfig()

    override suspend fun getReserve(denom: String): ReserveState =
        api.getReserve(denom)

    override suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup =
        api.getAssetByDenom(canonicalDenom)

    override suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup =
        api.getAssetById(assetId)

    override suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long
    ): CommitmentPathsAtRoot =
        api.getCommitmentPathsAtRoot(commitments, root, snapshotHeight)

    override suspend fun scanPrivacy(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 =
        api.getPrivacyScan(cursor)

    override suspend fun scanEvents(cursor: ScanCursor): ScanPage {
        val projection = runCatching { scanProjectionEvents(cursor) }
            .recoverCatching { error ->
                if (error.shouldFallbackFromScanEvents()) {
                    null
                } else {
                    throw error
                }
            }
            .getOrThrow()
        if (projection != null) return projection.toScanPage()

        val page = api.getEvents(
            cursor.toCosmosScanCursor()
        )
        return page.toScanPage(config.chainId)
    }

    override suspend fun scanProjectionEvents(cursor: ScanCursor): ScanEventsPage =
        api.getScanEvents(cursor.toCosmosScanCursor())

    override suspend fun submitDeposit(request: DepositSubmitRequest): TxResult {
        requireDepositProof(request)
        val creator = signer.address(config.accountPrefix)
        val msg = txBuilder.buildDepositMsg(creator, request)
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitTransfer(request: TransferSubmitRequest): TxResult {
        val creator = signer.address(config.accountPrefix)
        val msg = CosmosClairveilMsg.Transfer(
            creator = creator,
            payload = request.payload,
            payloadHash = request.payload.payloadHash(),
            proofBytes = request.proofBytes
        )
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult {
        val creator = signer.address(config.accountPrefix)
        val msg = CosmosClairveilMsg.Withdraw(
            creator = creator,
            payload = request.payload,
            amount = request.payload.input.amount.toCosmosCoin(config.denom),
            recipient = request.payload.transparentRecipient,
            chainId = request.payload.chainId,
            expiresAtUnix = request.payload.expiresAtUnix,
            payloadHash = request.payload.payloadHash(),
            nullifier = request.payload.input.nullifier,
            proofBytes = request.proofBytes
        )
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitBatchTransfer(request: BatchTransferSubmitRequest): TxResult {
        val creator = signer.address(config.accountPrefix)
        val msg = txBuilder.buildBatchTransferMsg(creator, request.payload, request.proof)
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult {
        request.payload.validate(
            nowUnix = requireRelayChainNowUnix(request.chainNowUnix),
            expectedChainId = config.chainId,
            expectedDenom = config.denom,
            expectedRecipientPrefix = config.accountPrefix
        )
        val creator = signer.address(config.accountPrefix)
        val msg = txBuilder.buildPreparedWithdrawMsg(creator, request.payload)
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitPreparedWithdraw(payload: PreparedWithdrawPayload): TxResult =
        super<ClairveilRelayedWithdrawGateway>.submitPreparedWithdraw(payload)

    private suspend fun signAndBroadcast(messages: List<CosmosClairveilMsg>): TxResult {
        val address = signer.address(config.accountPrefix)
        val account = api.getAccountInfo(address)
        val publicKey = signer.publicKey()
        val unsignedTx = txBuilder.buildUnsignedTx(
            signerAddress = address,
            accountInfo = account,
            messages = messages
        )
        val signRequest = try {
            txEncoder.buildSignRequest(unsignedTx, publicKey, config.chainId)
        } catch (e: UnsupportedOperationException) {
            throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, e.message ?: "Cosmos Tx encoder missing", e)
        }
        val signature = signer.signDirect(signRequest.signDocBytes)
        val signedTx = try {
            txEncoder.buildSignedTx(signRequest, signature)
        } catch (e: UnsupportedOperationException) {
            throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, e.message ?: "Cosmos Tx encoder missing", e)
        }
        val result = api.broadcastTx(signedTx.txRawBytes)
        if (result.code != 0) {
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Cosmos tx rejected with code ${result.code}: ${result.rawLog.orEmpty()}"
            )
        }
        return TxResult(txHash = result.txHash, heightOrBlock = result.height, rawResponse = result.rawLog)
    }

    private suspend fun listSpendableWithMerkle(assetId: AssetId): List<SpendableNote> {
        refreshStoredNullifierStatuses(noteStore.listTracked(assetId), spentFromEvents = emptyList())
        val spendable = noteStore.listSpendable(assetId)
        val available = reservationManager?.filterAvailableStoredNotes(spendable) ?: spendable
        val merkleByCommitment = batchMerklePathsForMissing(available)
        return available.map { stored ->
            val merklePath = stored.merklePath ?: merkleByCommitment[stored.commitment] ?: api.getMerklePath(stored.commitment)
            SpendableNote(
                note = stored.note,
                commitment = stored.commitment,
                merklePath = merklePath,
                nullifier = stored.nullifier
            )
        }
    }

    private suspend fun batchMerklePathsForMissing(stored: List<StoredNote>): Map<Bytes32, MerklePath> {
        val missing = stored.filter { it.merklePath == null }
        if (missing.size <= 1) return emptyMap()
        return runCatching {
            val tree = getTreeState()
            api.getCommitmentPathsAtRoot(
                commitments = missing.map { it.commitment },
                root = tree.root,
                snapshotHeight = tree.height
            ).paths.associate { item ->
                item.commitment to MerklePath(
                    root = tree.root,
                    siblings = item.siblings,
                    leafIndex = item.leafIndex,
                    pathHelper = item.pathHelper
                )
            }
        }.getOrDefault(emptyMap())
    }

    private suspend fun inputsWithCurrentRoot(inputs: List<SpendableNote>): List<SpendableNote> {
        if (inputs.isEmpty()) return inputs
        val tree = getTreeState()
        val paths = api.getCommitmentPathsAtRoot(
            commitments = inputs.map { it.commitment },
            root = tree.root,
            snapshotHeight = tree.height
        ).paths.associate { item ->
            item.commitment to MerklePath(
                root = tree.root,
                siblings = item.siblings,
                leafIndex = item.leafIndex,
                pathHelper = item.pathHelper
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
        payments: List<BatchTransferPayment>
    ): List<SpendableNote> {
        val target = payments.fold(BaseUnits.ZERO) { acc, payment -> acc + payment.amount }
        var total = BaseUnits.ZERO
        val selected = mutableListOf<SpendableNote>()
        for (note in spendable.sortedBy { it.note.amount.value }) {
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

    private fun io.clairveil.core.RecoveredNote.toStoredNote(material: PrivacyMaterial): StoredNote {
        val resolvedNote = note.withResolvedAssetId(AssetId(config.denom))
        return StoredNote(
            chainId = config.chainId,
            commitment = commitment,
            note = resolvedNote,
            nullifier = core.nullifier(resolvedNote, material),
            source = source
        )
    }

    private suspend fun reconcileSpentReservations() {
        val spentNotes = runCatching {
            noteStore.listTracked().filter { it.state == NoteSpendState.SPENT }
        }.getOrDefault(emptyList())
        reservationManager?.reconcileSpentNotes(spentNotes)
    }

    private suspend fun refreshStoredNullifierStatuses(stored: List<StoredNote>, spentFromEvents: List<Bytes32>) {
        val statuses = nullifierStatusesFor(stored, spentFromEvents)
        noteStore.setNullifierStatuses(statuses)
    }

    private suspend fun nullifierStatusesFor(
        stored: List<StoredNote>,
        spentFromEvents: List<Bytes32>
    ): List<NullifierStatus> {
        val eventSpent = spentFromEvents.toSet()
        val nullifiers = stored.mapNotNull { it.nullifier }.distinct()
        if (nullifiers.isEmpty()) return emptyList()
        val queried = runCatching { api.checkNullifiers(nullifiers) }
            .getOrElse {
                nullifiers.map { nullifier -> NullifierStatus.unknown(nullifier) }
            }
            .associateBy { it.nullifier }
        return nullifiers.map { nullifier ->
            if (nullifier in eventSpent) {
                NullifierStatus.spent(nullifier)
            } else {
                queried[nullifier] ?: NullifierStatus.unknown(nullifier)
            }
        }
    }

    private suspend fun prepareReservationBatch(
        plan: io.clairveil.core.TransferPlan,
        kind: String
    ): NoteReservationBatch? =
        reservationManager?.preparePlanReservation(plan = plan, kind = kind)

    private suspend fun prepareReservationBatch(
        inputs: List<SpendableNote>,
        kind: String
    ): NoteReservationBatch? =
        reservationManager?.prepareSpendableReservation(notes = inputs, kind = kind)

    private suspend fun markProofReady(batch: NoteReservationBatch?, payloadHash: String): NoteReservationBatch? =
        batch?.let { reservationManager?.markProofReady(it, payloadHash) ?: it }

    private suspend fun renewReservationLease(batch: NoteReservationBatch?): NoteReservationBatch? =
        batch?.let { reservationManager?.renewLease(it) ?: it }

    private suspend fun markBroadcastAttempting(
        batch: NoteReservationBatch?,
        reason: String
    ): NoteReservationBatch? =
        batch?.let { reservationManager?.markBroadcastAttempting(it, reason = reason) ?: it }

    private suspend fun markSubmitted(batch: NoteReservationBatch?, txHash: String) {
        val current = batch ?: return
        val manager = reservationManager ?: return
        if (txHash.isBlank()) {
            manager.markManualReview(current, "Broadcast returned a blank transaction hash")
            return
        }
        manager.markSubmitted(current, txHash)
    }

    private suspend fun recordRelayHandoff(batch: NoteReservationBatch?, payloadHash: String) {
        batch?.let { reservationManager?.recordRelayHandoff(it, payloadHash) }
    }

    private suspend fun handleReservationFailure(
        batch: NoteReservationBatch?,
        proofReady: Boolean,
        broadcastStarted: Boolean,
        error: Throwable
    ) {
        val manager = reservationManager ?: return
        if (batch == null) return
        runCatching {
            if (!proofReady) {
                manager.releaseReservedOrProving(batch)
            } else if (broadcastStarted) {
                manager.markManualReview(
                    batch = batch,
                    error = error.message.orEmpty(),
                    metadata = mapOf("reconcile_reason" to "ambiguous_broadcast_without_tx_identity")
                )
            } else {
                manager.markBroadcastRejected(batch, error.message.orEmpty())
            }
        }
    }

    private suspend fun getAuditDisclosureTargetPubKey(): ByteArray {
        val pubKeyHex = api.getAuditConfig().auditMasterPubKeyHex
        if (pubKeyHex.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Chain audit master pubkey is not configured")
        }
        return Hex.decode(pubKeyHex)
    }
    private suspend fun buildDepositRequest(note: ClairveilNote): DepositSubmitRequest {
        val request = DepositSubmitRequest(
            assetId = note.assetId,
            amount = note.amount,
            commitment = core.noteCommitment(note),
            encryptedNote = core.encryptNote(note)
        )
        if (!config.requireDepositProof) {
            return request
        }
        val proof = prover.proveDeposit(DepositProverRequest.fromNote(note, request.commitment))
        return request.copy(proofBytes = proof.proofBytes)
    }

    private fun requireDepositProof(request: DepositSubmitRequest) {
        if (config.requireDepositProof && !request.hasProof) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Cosmos deposit proof is required by this Clairveil chain config"
            )
        }
    }

    private fun ScanCursor.advancesFrom(previous: ScanCursor): Boolean =
        heightOrBlock > previous.heightOrBlock ||
            sequence > previous.sequence ||
            pageToken != previous.pageToken
}
