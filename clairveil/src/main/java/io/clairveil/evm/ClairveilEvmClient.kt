package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.AuditConfig
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferOutputMode
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.BatchTransferSubmitRequest
import io.clairveil.core.Bech32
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
import io.clairveil.core.TransferPayload
import io.clairveil.core.TransferRecipient
import io.clairveil.core.TransferSubmitRequest
import io.clairveil.core.TreeState
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawPayload
import io.clairveil.core.WithdrawSubmitRequest
import io.clairveil.core.asValidatedAfter
import io.clairveil.core.requireRelayChainNowUnix
import io.clairveil.core.withResolvedAssetId
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.CosmosAmountParser
import io.clairveil.cosmos.HttpClairveilCosmosApi
import io.clairveil.cosmos.shouldFallbackFromPrivacyScan
import io.clairveil.cosmos.toCosmosScanCursor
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

public class ClairveilEvmClient(
    public val config: ClairveilEvmConfig,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val api: ClairveilCosmosApi,
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
    private val reservationManager: ClairveilNoteReservationManager? = null,
    private val abi: ClairveilPrivacyAbiAdapter = ClairveilEvmPrecompileAbiAdapter(
        precompileAddress = config.privacyPrecompileAddress,
        depositProofAbiEnabled = config.depositProofAbiEnabled
    ),
    private val core: ClairveilCore = ClairveilCore(),
    private val eventScanner: EvmPrivacyEventScanner = DefaultEvmPrivacyEventScanner(config, rpc, api)
) : ClairveilChainGateway, ClairveilRelayedWithdrawGateway {
    private val eventDecryptor = ClairveilEventDecryptor(core)

    public companion object {
        private const val DEFAULT_SCAN_PAGE_LIMIT = 200
        private const val DEFAULT_SCAN_MAX_PAGES = 1_000
        private const val DEFAULT_PRIVACY_SCAN_MAX_BYTES = 4L * 1024L * 1024L
        private val DEFAULT_SCAN_EVENT_TYPES = listOf("deposit", "shielded_transfer", "withdraw")
        private val DEFAULT_PRIVACY_SCAN_EVENT_TYPES = listOf("deposit", "shielded_transfer", "batch_transfer", "withdraw")

        public fun create(
            config: ClairveilEvmConfig,
            rpc: EvmRpcClient,
            signer: EvmSigner,
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
            reservationManager: ClairveilNoteReservationManager? = null,
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.toCosmosQueryConfig()),
            abi: ClairveilPrivacyAbiAdapter = ClairveilEvmPrecompileAbiAdapter(
                precompileAddress = config.privacyPrecompileAddress,
                depositProofAbiEnabled = config.depositProofAbiEnabled
            ),
            eventScanner: EvmPrivacyEventScanner? = null
        ): ClairveilEvmClient = ClairveilEvmClient(
            config = config,
            rpc = rpc,
            signer = signer,
            api = api,
            prover = prover,
            noteStore = noteStore,
            reservationManager = reservationManager,
            abi = abi,
            eventScanner = eventScanner ?: DefaultEvmPrivacyEventScanner(config, rpc, api)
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
            height = config.deploymentBlock,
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
                    "Privacy scan v2 cursor did not advance at height/block ${cursor.height}, " +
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
            heightOrBlock = config.deploymentBlock,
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
                    "Privacy scan cursor did not advance at height/block ${cursor.heightOrBlock}, sequence ${cursor.sequence}"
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
        val baseUnits = CosmosAmountParser.parseAmount(amount, config.toCosmosQueryConfig())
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
        requirePrecompileCapability(config.precompileCapabilities.transferEnabled, "transfer")
        val assetId = recipients.firstOrNull()?.assetId
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Transfer recipients must not be empty")
        val spendable = listSpendableWithMerkle(assetId)
        var plan = io.clairveil.core.ClairveilPlanner.planTransfer(
            spendableNotes = spendable,
            recipients = recipients,
            changeAddress = changeAddress
        )
        plan = plan.copy(inputs = inputsWithCurrentRoot(plan.inputs))
        var reservationBatch = prepareReservationBatch(
            plan = plan,
            kind = ClairveilNoteReservationManager.KIND_TRANSFER
        )
        var proofReady = false
        var broadcastStarted = false
        try {
            val outputNotes = (plan.recipients + listOfNotNull(plan.change)).map {
                core.createNote(it.assetId, it.amount, it.address, it.memo)
            }
            val root = plan.inputs.first().merklePath.root
            val payload = core.buildTransferPayload(
                inputs = plan.inputs,
                outputNotes = outputNotes,
                material = material,
                root = root,
                creator = signerAccountAddress(),
                chainId = config.chainId,
                assetDenom = config.denom,
                auditDisclosureTargetPubKey = getAuditDisclosureTargetPubKey(),
                userDisclosureOptions = userDisclosureOptions,
                includeSelfViewDisclosure = config.precompileCapabilities.selfViewDisclosureEnabled
            )
            val proof = prover.proveTransfer(TransferProverRequest(payload = payload.forTransferProver()))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash().toHex())
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "evm_transfer")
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
        requirePrecompileCapability(config.precompileCapabilities.batchTransferEnabled, "batch transfer")
        val assetId = payments.firstOrNull()?.assetId
            ?: throw ClairveilException(ClairveilErrorCode.INVALID_PAYLOAD, "Batch transfer payments must not be empty")
        val selected = selectBatchInputs(listSpendableWithMerkle(assetId), payments)
        var plan = core.planBatchTransfer(
            spendableNotes = selected,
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
            val auditKey = audit.auditMasterPubKeyHex.takeIf { it.isNotBlank() }?.let(Hex::decode)
                ?: throw ClairveilException(
                    ClairveilErrorCode.MALFORMED_RESPONSE,
                    "Chain audit master pubkey is not configured"
                )
            val payload = core.buildBatchTransferPayload(
                plan = plan,
                material = material,
                creator = signerAccountAddress(),
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix,
                auditKeyId = audit.auditKeyId,
                auditKeyEpoch = audit.auditKeyEpoch,
                auditDisclosureTargetPubKey = auditKey
            )
            val proof = prover.proveBatchTransfer(BatchTransferProverRequest(payload = payload))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash)
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "evm_batch_transfer")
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
            amount = CosmosAmountParser.parseAmount(amount, config.toCosmosQueryConfig()),
            transparentRecipient = transparentRecipient,
            material = material
        )
    }

    public suspend fun withdraw(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.withdrawEnabled, "withdraw")
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = inputsWithCurrentRoot(
            listOf(io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount))
        ).single()
        var reservationBatch = prepareReservationBatch(
            inputs = listOf(input),
            kind = ClairveilNoteReservationManager.KIND_WITHDRAW
        )
        var proofReady = false
        var broadcastStarted = false
        try {
            val expiresAtUnix = (System.currentTimeMillis() / 1_000L) + 600L
            val normalizedRecipient = normalizeTransparentRecipient(transparentRecipient)
            val payload = core.buildWithdrawPayload(
                input = input,
                material = material,
                root = input.merklePath.root,
                transparentRecipient = normalizedRecipient,
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix
            )
            val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload.forWithdrawProver()))
            reservationBatch = renewReservationLease(reservationBatch)
            reservationBatch = markProofReady(reservationBatch, payload.payloadHash().toHex())
            proofReady = true
            reservationBatch = markBroadcastAttempting(reservationBatch, reason = "evm_withdraw")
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
            amount = CosmosAmountParser.parseAmount(amount, config.toCosmosQueryConfig()),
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
        requirePrecompileCapability(config.precompileCapabilities.relayedWithdrawEnabled, "relayed withdraw")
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
            val normalizedRecipient = normalizeTransparentRecipient(transparentRecipient)
            val payload = core.buildWithdrawPayload(
                input = input,
                material = material,
                root = input.merklePath.root,
                transparentRecipient = normalizedRecipient,
                chainId = config.chainId,
                expiresAtUnix = expiresAtUnix
            )
            val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload.forWithdrawProver()))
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
        displayName = config.displayName ?: config.chainId,
        shieldedAddressPrefix = config.shieldedAddressPrefix
    )

    override suspend fun getTreeState(): TreeState {
        return api.getChainReport().treeState
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Tree state was not available")
    }

    override suspend fun getMerklePath(commitment: Bytes32): MerklePath =
        api.getMerklePath(commitment)

    override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean =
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

    override suspend fun scanPrivacy(cursor: PrivacyScanCursorV1): PrivacyScanPageV2 =
        api.getPrivacyScan(cursor)

    override suspend fun scanEvents(cursor: ScanCursor): ScanPage =
        eventScanner.scanEvents(cursor)

    override suspend fun scanProjectionEvents(cursor: ScanCursor): ScanEventsPage =
        api.getScanEvents(cursor.toCosmosScanCursor())

    override suspend fun submitDeposit(request: DepositSubmitRequest): TxResult {
        validateDepositRequest(request)
        ensurePrivacyDeployment("deposit")
        val tx = signAndSend(abi.encodeDeposit(request))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireDeposit(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedAmount = request.amount.value.toString() + request.assetId.value,
                expectedCommitment = request.commitment
            )
        }
        return tx
    }

    override suspend fun submitTransfer(request: TransferSubmitRequest): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.transferEnabled, "transfer")
        ensurePrivacyDeployment("transfer")
        val tx = signAndSend(abi.encodeTransfer(request.payload, request.proofBytes))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedRoot = request.payload.root
            )
        }
        return tx
    }

    public suspend fun submitTransferWithAuthorization(
        request: TransferSubmitRequest,
        authorization: EvmPrivacyActionAuthorization
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.transferEnabled, "authorized transfer")
        ensurePrivacyDeployment("authorized transfer")
        val tx = signAndSend(abi.encodeTransferWithAuthorization(request.payload, request.proofBytes, authorization))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedRoot = request.payload.root
            )
        }
        return tx
    }

    override suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.withdrawEnabled, "withdraw")
        ensurePrivacyDeployment("withdraw")
        val tx = signAndSend(abi.encodeWithdraw(request.payload, request.proofBytes))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireWithdraw(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedAmount = request.payload.input.amount.value.toString() + request.payload.assetDenom,
                expectedRecipient = ClairveilEvmAddressCodec.withdrawRecipientHex(request.payload)
            )
        }
        return tx
    }

    public suspend fun submitWithdrawWithAuthorization(
        request: WithdrawSubmitRequest,
        authorization: EvmPrivacyActionAuthorization
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.withdrawEnabled, "authorized withdraw")
        ensurePrivacyDeployment("authorized withdraw")
        val tx = signAndSend(abi.encodeWithdrawWithAuthorization(request.payload, request.proofBytes, authorization))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireWithdraw(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedAmount = request.payload.input.amount.value.toString() + request.payload.assetDenom,
                expectedRecipient = ClairveilEvmAddressCodec.withdrawRecipientHex(request.payload)
            )
        }
        return tx
    }

    override suspend fun submitBatchTransfer(request: BatchTransferSubmitRequest): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.batchTransferEnabled, "batch transfer")
        ensurePrivacyDeployment("batch transfer")
        val tx = signAndSend(abi.encodeBatchTransfer(request.payload, request.proof))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireSingleProofBatchTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedRoot = request.payload.root,
                expectedInputCount = request.payload.inputs.size,
                expectedOutputCount = request.payload.outputs.size
            )
        }
        return tx
    }

    public suspend fun submitBatchTransferWithAuthorization(
        request: BatchTransferSubmitRequest,
        authorization: EvmPrivacyActionAuthorization
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.batchTransferEnabled, "authorized batch transfer")
        ensurePrivacyDeployment("authorized batch transfer")
        val tx = signAndSend(abi.encodeBatchTransferWithAuthorization(request.payload, request.proof, authorization))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireSingleProofBatchTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedRoot = request.payload.root,
                expectedInputCount = request.payload.inputs.size,
                expectedOutputCount = request.payload.outputs.size
            )
        }
        return tx
    }

    public suspend fun submitDirectBatchTransfer(
        batchId: Bytes32,
        requests: List<EvmBatchTransferRequest>
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.batchTransferEnabled, "direct batch transfer")
        ensurePrivacyDeployment("direct batch transfer")
        val tx = signAndSend(abi.encodeDirectBatchTransfer(batchId, requests))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireDirectBatchTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedBatchId = batchId,
                expectedRoots = requests.map { it.payload.root }
            )
        }
        return tx
    }

    public suspend fun submitDirectBatchTransferWithAuthorization(
        batchId: Bytes32,
        requests: List<EvmAuthorizedBatchTransferRequest>
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.batchTransferEnabled, "authorized direct batch transfer")
        ensurePrivacyDeployment("authorized direct batch transfer")
        val tx = signAndSend(abi.encodeDirectBatchTransferWithAuthorization(batchId, requests))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireDirectBatchTransfer(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedBatchId = batchId,
                expectedRoots = requests.map { it.request.payload.root }
            )
        }
        return tx
    }

    override suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.relayedWithdrawEnabled, "relayed withdraw")
        ensurePrivacyDeployment("relay withdraw")
        request.payload.validate(
            nowUnix = requireRelayChainNowUnix(request.chainNowUnix),
            expectedChainId = config.chainId,
            expectedDenom = config.denom,
            expectedRecipientPrefix = config.accountPrefix
        )
        val tx = signAndSend(abi.encodePreparedWithdraw(request.payload))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireWithdraw(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedAmount = request.payload.amount,
                expectedRecipient = ClairveilEvmAddressCodec.withdrawRecipientHex(request.payload)
            )
        }
        return tx
    }

    public suspend fun submitPreparedWithdrawWithAuthorization(
        request: PreparedWithdrawSubmitRequest,
        authorization: EvmPrivacyActionAuthorization
    ): TxResult {
        requirePrecompileCapability(config.precompileCapabilities.relayedWithdrawEnabled, "authorized relay withdraw")
        ensurePrivacyDeployment("authorized relay withdraw")
        request.payload.validate(
            nowUnix = requireRelayChainNowUnix(request.chainNowUnix),
            expectedChainId = config.chainId,
            expectedDenom = config.denom,
            expectedRecipientPrefix = config.accountPrefix
        )
        val tx = signAndSend(abi.encodePreparedWithdrawWithAuthorization(request.payload, authorization))
        if (config.requirePrivacyReceiptVerification) {
            ClairveilEvmReceiptVerifier.requireWithdraw(
                tx = tx,
                precompileAddress = config.privacyPrecompileAddress,
                expectedAmount = request.payload.amount,
                expectedRecipient = ClairveilEvmAddressCodec.withdrawRecipientHex(request.payload)
            )
        }
        return tx
    }

    override suspend fun submitPreparedWithdraw(payload: PreparedWithdrawPayload): TxResult =
        super<ClairveilRelayedWithdrawGateway>.submitPreparedWithdraw(payload)

    private suspend fun ensurePrivacyDeployment(operation: String) {
        if (!config.requirePrivacyDeploymentSignal) return
        val report = runCatching { api.getChainReport() }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy $operation requires a deployed Clairveil privacy module, but chain capability probing failed: ${error.message}",
                error
            )
        }
        if (!report.hasPrivacyDeploymentSignal) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Clairveil EVM privacy $operation is not deployed on this endpoint. " +
                    "No Clairveil module was found in node_info and /clairveil/privacy/v1 queries are unavailable; refusing to send or scan privacy calldata for ${config.privacyPrecompileAddress}."
            )
        }
    }

    private suspend fun signAndSend(call: EvmCall): TxResult {
        val raw = signer.signTransaction(call)
        return rpc.sendRawTransaction(raw)
    }

    private suspend fun signerAccountAddress(): String {
        val addressBytes = Hex.decode(signer.address()).asEvmAddressBytes("signer address")
        return Bech32.encode(config.accountPrefix, addressBytes)
    }

    private fun normalizeTransparentRecipient(value: String): String {
        if (!value.startsWith("0x", ignoreCase = true)) return value
        val addressBytes = Hex.decode(value).asEvmAddressBytes("transparentRecipient")
        return Bech32.encode(config.accountPrefix, addressBytes)
    }

    private fun TransferPayload.forTransferProver(): TransferPayload {
        val proverPrefix = config.transferProverAccountPrefix?.trim().orEmpty()
        if (proverPrefix.isBlank() || proverPrefix == config.accountPrefix) return this
        val creatorBytes = Bech32.decode(creator).second
        return copy(creator = Bech32.encode(proverPrefix, creatorBytes))
    }

    private fun WithdrawPayload.forWithdrawProver(): WithdrawPayload {
        val proverPrefix = config.withdrawProverAccountPrefix?.trim().orEmpty()
        if (proverPrefix.isBlank() || proverPrefix == config.accountPrefix) return this
        val recipientBytes = ClairveilEvmAddressCodec.withdrawRecipientBytes(this)
        return copy(
            transparentRecipient = Bech32.encode(proverPrefix, recipientBytes),
            recipientBytes = recipientBytes
        )
    }

    private suspend fun buildDepositRequest(note: ClairveilNote): DepositSubmitRequest {
        val request = DepositSubmitRequest(
            assetId = note.assetId,
            amount = note.amount,
            commitment = core.noteCommitment(note),
            encryptedNote = core.encryptNote(note)
        )
        ensureDepositProofAbiEnabled()
        val proof = prover.proveDeposit(DepositProverRequest.fromNote(note, request.commitment))
        return request.copy(proofBytes = proof.proofBytes)
    }

    private fun validateDepositRequest(request: DepositSubmitRequest) {
        if (!request.hasProof) {
            throw ClairveilException(
                ClairveilErrorCode.INVALID_PAYLOAD,
                "Deposit proof is required by the current EVM Clairveil deposit ABI"
            )
        }
        if (request.hasProof && !config.depositProofAbiEnabled) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Deposit proof bytes are present but the configured privacy precompile deposit ABI does not accept proof bytes"
            )
        }
    }

    private fun ensureDepositProofAbiEnabled() {
        if (!config.depositProofAbiEnabled) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "EVM deposit proof is enabled in the client flow, but the configured privacy precompile deposit ABI does not accept proof bytes"
            )
        }
    }

    private fun requirePrecompileCapability(enabled: Boolean, operation: String) {
        if (!enabled) {
            throw ClairveilException(
                ClairveilErrorCode.UNSUPPORTED_OPERATION,
                "Configured Clairveil EVM privacy precompile does not support $operation"
            )
        }
    }

    private suspend fun listSpendableWithMerkle(assetId: AssetId): List<SpendableNote> {
        refreshStoredNullifierStatuses(noteStore.listTracked(assetId), spentFromEvents = emptyList())
        val spendable = noteStore.listSpendable(assetId)
        val available = reservationManager?.filterAvailableStoredNotes(spendable) ?: spendable
        return available.map { stored ->
            val merklePath = stored.merklePath ?: api.getMerklePath(stored.commitment)
            SpendableNote(
                note = stored.note,
                commitment = stored.commitment,
                merklePath = merklePath,
                nullifier = stored.nullifier
            )
        }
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
        val target = payments.fold(BaseUnits.ZERO) { total, payment -> total + payment.amount }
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

    private fun ScanCursor.advancesFrom(previous: ScanCursor): Boolean =
        heightOrBlock > previous.heightOrBlock ||
            sequence > previous.sequence ||
            pageToken != previous.pageToken
}
