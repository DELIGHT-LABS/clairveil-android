package io.clairveil.cosmos

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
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
import io.clairveil.core.TransferRecipient
import io.clairveil.core.TransferSubmitRequest
import io.clairveil.core.TreeState
import io.clairveil.core.TxResult
import io.clairveil.core.WithdrawSubmitRequest
import io.clairveil.core.withResolvedAssetId
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.UnsupportedClairveilProverClient
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.StoredNote
import org.json.JSONObject
import java.math.BigInteger

public class ClairveilCosmosClient(
    public val config: ClairveilCosmosConfig,
    private val api: ClairveilCosmosApi,
    private val signer: CosmosClairveilSigner,
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
    private val txEncoder: CosmosTxEncoder = ProtobufCosmosTxEncoder(),
    private val core: ClairveilCore = ClairveilCore()
) : ClairveilChainGateway {
    private val txBuilder = CosmosClairveilTxBuilder(config)
    private val eventDecryptor = ClairveilEventDecryptor(core)

    public companion object {
        public fun create(
            config: ClairveilCosmosConfig,
            signer: CosmosClairveilSigner,
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            noteStore: ClairveilNoteStore = InMemoryClairveilNoteStore(),
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config),
            txEncoder: CosmosTxEncoder = ProtobufCosmosTxEncoder()
        ): ClairveilCosmosClient = ClairveilCosmosClient(
            config = config,
            api = api,
            signer = signer,
            prover = prover,
            noteStore = noteStore,
            txEncoder = txEncoder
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
        val creator = signer.address(config.accountPrefix)
        val payload = core.buildTransferPayload(
            inputs = plan.inputs,
            outputNotes = outputNotes,
            material = material,
            root = root,
            creator = creator,
            assetDenom = config.denom,
            auditDisclosureTargetPubKey = getAuditDisclosureTargetPubKey(),
            userDisclosureOptions = userDisclosureOptions
        )
        val proof = prover.proveTransfer(TransferProverRequest(payload = payload))
        return submitTransfer(TransferSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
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
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount)
        val expiresAtUnix = (System.currentTimeMillis() / 1_000L) + 600L
        val payload = core.buildWithdrawPayload(
            input = input,
            material = material,
            root = input.merklePath.root,
            transparentRecipient = transparentRecipient,
            chainId = config.chainId,
            expiresAtUnix = expiresAtUnix
        )
        val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload))
        return submitWithdraw(WithdrawSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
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

    public suspend fun prepareWithdrawForRelay(
        amount: BaseUnits,
        transparentRecipient: String,
        material: PrivacyMaterial,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): PreparedWithdrawPayload {
        val spendable = listSpendableWithMerkle(AssetId(config.denom))
        val input = io.clairveil.core.ClairveilPlanner.planWithdraw(spendable, AssetId(config.denom), amount)
        val payload = core.buildWithdrawPayload(
            input = input,
            material = material,
            root = input.merklePath.root,
            transparentRecipient = transparentRecipient,
            chainId = config.chainId,
            expiresAtUnix = expiresAtUnix
        )
        val proof = prover.proveWithdraw(WithdrawProverRequest(payload = payload))
        return PreparedWithdrawPayload.fromWithdrawPayload(payload, proof.proofBytes)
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

    override suspend fun scanEvents(cursor: ScanCursor): ScanPage {
        val page = api.getEvents(
            CosmosScanCursor(
                height = cursor.heightOrBlock,
                pageKey = cursor.pageToken,
                limit = cursor.limit
            )
        )
        return page.toScanPage(config.chainId)
    }

    override suspend fun submitDeposit(request: DepositSubmitRequest): TxResult {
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
            chainId = config.chainId,
            expiresAtUnix = request.payload.expiresAtUnix,
            payloadHash = request.payload.payloadHash(),
            nullifier = request.payload.input.nullifier,
            proofBytes = request.proofBytes
        )
        return signAndBroadcast(listOf(msg))
    }

    override suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult {
        request.payload.validate(
            expectedChainId = config.chainId,
            expectedDenom = config.denom,
            expectedRecipientPrefix = config.accountPrefix
        )
        val creator = signer.address(config.accountPrefix)
        val msg = txBuilder.buildPreparedWithdrawMsg(creator, request.payload)
        return signAndBroadcast(listOf(msg))
    }

    public suspend fun submitPreparedWithdraw(payload: PreparedWithdrawPayload): TxResult =
        submitPreparedWithdraw(PreparedWithdrawSubmitRequest(payload))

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

@Suppress("UNUSED_PARAMETER")
private fun unused(bigInteger: BigInteger) = Unit
