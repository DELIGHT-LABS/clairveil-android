package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bech32
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilChainConfig
import io.clairveil.core.ClairveilChainGateway
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilEventDecryptor
import io.clairveil.core.ClairveilException
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NoteScanResult
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PreparedWithdrawSubmitRequest
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.ScanCursor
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
import io.clairveil.core.withResolvedAssetId
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.CosmosAmountParser
import io.clairveil.cosmos.HttpClairveilCosmosApi
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.UnsupportedClairveilProverClient
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.StoredNote
import org.json.JSONObject

public class ClairveilEvmClient(
    public val config: ClairveilEvmConfig,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val api: ClairveilCosmosApi,
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
    private val abi: ClairveilPrivacyAbiAdapter = ClairveilEvmPrecompileAbiAdapter(config.privacyPrecompileAddress),
    private val core: ClairveilCore = ClairveilCore(),
    private val eventScanner: EvmPrivacyEventScanner = DefaultEvmPrivacyEventScanner(config, rpc, api)
) : ClairveilChainGateway {
    private val eventDecryptor = ClairveilEventDecryptor(core)

    public companion object {
        public fun create(
            config: ClairveilEvmConfig,
            rpc: EvmRpcClient,
            signer: EvmSigner,
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.toCosmosQueryConfig()),
            abi: ClairveilPrivacyAbiAdapter = ClairveilEvmPrecompileAbiAdapter(config.privacyPrecompileAddress),
            eventScanner: EvmPrivacyEventScanner? = null
        ): ClairveilEvmClient = ClairveilEvmClient(
            config = config,
            rpc = rpc,
            signer = signer,
            api = api,
            prover = prover,
            noteStore = noteStore,
            abi = abi,
            eventScanner = eventScanner ?: DefaultEvmPrivacyEventScanner(config, rpc, api)
        )
    }

    public fun deriveAccount(rootSeed: RootSeed): PrivacyMaterial =
        core.derivePrivacyMaterial(rootSeed, addressPrefix = config.shieldedAddressPrefix, context = config.chainId)

    public suspend fun scanNotes(material: PrivacyMaterial): NoteScanResult {
        val cursor = noteStore.getCursor(config.chainId) ?: ScanCursor(config.chainId)
        val page = scanEvents(cursor)
        val scan = eventDecryptor.decrypt(page.events, material)
        val stored = scan.recoveredNotes.map { recovered ->
            val note = recovered.note.withResolvedAssetId(AssetId(config.denom))
            StoredNote(
                chainId = config.chainId,
                commitment = recovered.commitment,
                note = note,
                source = recovered.source
            )
        }
        noteStore.upsert(stored)
        noteStore.markSpent(scan.spentNullifiers)
        page.nextCursor?.let { noteStore.setCursor(config.chainId, it) }
        return scan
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
        val request = DepositSubmitRequest(
            assetId = note.assetId,
            amount = note.amount,
            commitment = core.noteCommitment(note),
            encryptedNote = core.encryptNote(note)
        )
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
        val spendable = listSpendableWithMerkle(assetId)
        val plan = io.clairveil.core.ClairveilPlanner.planTransfer(
            spendableNotes = spendable,
            recipients = recipients,
            changeAddress = changeAddress
        )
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
            assetDenom = config.denom,
            auditDisclosureTargetPubKey = getAuditDisclosureTargetPubKey(),
            userDisclosureOptions = userDisclosureOptions
        )
        val proof = prover.proveTransfer(TransferProverRequest(payload = payload.forTransferProver()))
        return submitTransfer(TransferSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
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
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount)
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
        return submitWithdraw(WithdrawSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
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

    public suspend fun prepareWithdrawForRelay(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): PreparedWithdrawPayload {
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount)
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
        return PreparedWithdrawPayload.fromWithdrawPayload(payload, proof.proofBytes)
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

    override suspend fun scanEvents(cursor: ScanCursor): ScanPage =
        eventScanner.scanEvents(cursor)

    override suspend fun submitDeposit(request: DepositSubmitRequest): TxResult {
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

    override suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult {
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

    override suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult {
        ensurePrivacyDeployment("relay withdraw")
        request.payload.validate(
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

    public suspend fun submitPreparedWithdraw(payload: PreparedWithdrawPayload): TxResult =
        submitPreparedWithdraw(PreparedWithdrawSubmitRequest(payload))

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
        val raw = signer.signTransaction(call.withDefaultGas())
        return rpc.sendRawTransaction(raw)
    }

    private fun EvmCall.withDefaultGas(): EvmCall =
        if (gasLimit == null) copy(gasLimit = config.gasLimit) else this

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

    private suspend fun listSpendableWithMerkle(assetId: AssetId): List<SpendableNote> {
        return noteStore.listSpendable(assetId).map { stored ->
            val merklePath = stored.merklePath ?: api.getMerklePath(stored.commitment)
            SpendableNote(
                note = stored.note,
                commitment = stored.commitment,
                merklePath = merklePath,
                nullifier = stored.nullifier
            )
        }
    }

    private suspend fun getAuditDisclosureTargetPubKey(): ByteArray {
        val auditConfig = api.getChainReport().auditConfigJson
            ?: throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Audit config was not available")
        val pubKeyHex = JSONObject(auditConfig).optString("audit_master_pubkey_hex", "")
        if (pubKeyHex.isBlank()) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Chain audit master pubkey is not configured")
        }
        return Hex.decode(pubKeyHex)
    }
}
