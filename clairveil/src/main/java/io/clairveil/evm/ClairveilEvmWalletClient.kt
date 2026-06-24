package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilEventDecryptor
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilPlanner
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.ScanCursor
import io.clairveil.core.ShieldedAddress
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferRecipient
import io.clairveil.core.TransferSubmitRequest
import io.clairveil.core.WithdrawSubmitRequest
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.HttpClairveilCosmosApi
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.UnsupportedClairveilProverClient
import io.clairveil.prover.WithdrawProverRequest
import org.json.JSONObject

public class ClairveilEvmWalletClient(
    public val config: ClairveilEvmWalletConfig,
    private val rpc: EvmRpcClient,
    private val signer: EvmSigner,
    private val api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.evm.toCosmosQueryConfig()),
    private val prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
    private val core: ClairveilCore = ClairveilCore(),
    private val transparentBalanceReader: ClairveilEvmTransparentBalanceReader = DefaultClairveilEvmTransparentBalanceReader(config.evm, rpc)
) {
    private val eventDecryptor = ClairveilEventDecryptor(core)
    private val evmClient = ClairveilEvmClient.create(
        config = config.evm,
        rpc = rpc,
        signer = signer,
        prover = prover,
        api = api
    )

    public companion object {
        public fun create(
            config: ClairveilEvmWalletConfig,
            signer: EvmSigner,
            rpc: EvmRpcClient = JavaNetEvmRpcClient(config.evm.rpcUrl),
            api: ClairveilCosmosApi = HttpClairveilCosmosApi(config.evm.toCosmosQueryConfig()),
            prover: ClairveilProverClient = UnsupportedClairveilProverClient(),
            transparentBalanceReader: ClairveilEvmTransparentBalanceReader? = null
        ): ClairveilEvmWalletClient = ClairveilEvmWalletClient(
            config = config,
            rpc = rpc,
            signer = signer,
            api = api,
            prover = prover,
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
        val spendable = scannedNotes.filter {
            it.spendable() && it.note.assetId == AssetId(config.evm.denom)
        }
        val shielded = spendable.fold(BaseUnits.ZERO) { acc, note -> acc + note.note.amount }
        return ClairveilEvmBalance(
            transparentWei = transparent.amount,
            transparentError = transparent.error,
            shieldedBaseUnits = shielded,
            shieldedSpendableNotes = spendable.sortedBy { it.note.amount.value },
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
                val nullifier = core.nullifier(recoveredNote.note, account.material)
                recovered[recoveredNote.commitment] = ClairveilEvmRecoveredNote(
                    note = recoveredNote.note,
                    commitment = recoveredNote.commitment,
                    nullifier = nullifier,
                    txHash = recoveredNote.source.txHash,
                    heightOrBlock = recoveredNote.source.height,
                    isSpent = nullifier in spentNullifiers
                )
            }
            cursor = page.nextCursor
        }
        val spent = spentNullifiers.toSet()
        val notes = recovered.values
            .map { note -> note.copy(isSpent = note.isSpent || note.nullifier in spent) }
            .sortedWith(compareBy<ClairveilEvmRecoveredNote> { it.heightOrBlock ?: 0L }.thenBy { it.txHash.orEmpty() })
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
        requireTransparentBalance: Boolean = true
    ): ClairveilEvmDepositResult {
        ensurePrivacyDeployed("deposit")
        if (requireTransparentBalance) {
            val balance = transparentBalanceReader.read(account).amount
                ?: throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "Transparent native balance was unavailable before deposit"
                )
            if (balance < amount.value) {
                throw ClairveilException(
                    ClairveilErrorCode.INVALID_AMOUNT,
                    "Insufficient transparent native balance: balance=$balance${config.evm.denom}, deposit=${amount.value}${config.evm.denom}"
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
        val tx = evmClient.submitDeposit(
            DepositSubmitRequest(
                assetId = note.assetId,
                amount = note.amount,
                commitment = commitment,
                encryptedNote = encryptedNote
            )
        )
        return ClairveilEvmDepositResult(
            tx = tx,
            note = note,
            commitment = commitment,
            encryptedNote = encryptedNote,
            amount = amount
        )
    }

    public suspend fun transfer(
        account: ClairveilEvmAccount,
        recipient: ShieldedAddress,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null
    ): ClairveilEvmTransferResult {
        ensurePrivacyDeployed("transfer")
        val spendable = spendableWithMerkle(scannedNotes)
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
        val outputNotes = (plan.recipients + listOfNotNull(plan.change)).map {
            core.createNote(it.assetId, it.amount, it.address, it.memo)
        }
        val payload = core.buildTransferPayload(
            inputs = plan.inputs,
            outputNotes = outputNotes,
            material = account.material,
            root = plan.inputs.first().merklePath.root,
            creator = account.accountAddress,
            assetDenom = config.evm.denom,
            auditDisclosureTargetPubKey = auditMasterPublicKey()
        )
        val proof = runCatching {
            prover.proveTransfer(TransferProverRequest(payload = payload))
        }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Clairveil EVM privacy transfer proof generation failed. Check proverEndpoint and run clairveil-proverd with join-split artifacts: ${error.message}",
                error
            )
        }
        val tx = evmClient.submitTransfer(TransferSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
        return ClairveilEvmTransferResult(
            tx = tx,
            payload = payload,
            selectedInputCount = plan.inputs.size,
            outputCount = plan.recipients.size + if (plan.change != null) 1 else 0,
            changeAmount = plan.change?.amount
        )
    }

    public suspend fun transfer(
        account: ClairveilEvmAccount,
        recipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        memo: String? = null
    ): ClairveilEvmTransferResult = transfer(
        account = account,
        recipient = ShieldedAddressCodec.decode(recipient),
        amount = amount,
        scannedNotes = scannedNotes,
        memo = memo
    )

    public suspend fun withdraw(
        account: ClairveilEvmAccount,
        transparentRecipient: String,
        amount: BaseUnits,
        scannedNotes: List<ClairveilEvmRecoveredNote>,
        expiresAtUnix: Long = (System.currentTimeMillis() / 1_000L) + 600L
    ): ClairveilEvmWithdrawResult {
        ensurePrivacyDeployed("withdraw")
        val selected = ClairveilPlanner.planWithdraw(
            spendableNotes = spendableWithMerkle(scannedNotes),
            assetId = AssetId(config.evm.denom),
            amount = amount
        )
        val payload = core.buildWithdrawPayload(
            input = selected,
            material = account.material,
            root = selected.merklePath.root,
            transparentRecipient = transparentRecipient.normalizeTransparentRecipient(config.evm.accountPrefix),
            chainId = config.evm.chainId,
            expiresAtUnix = expiresAtUnix
        )
        val proof = runCatching {
            prover.proveWithdraw(WithdrawProverRequest(payload = payload))
        }.getOrElse { error ->
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Clairveil EVM privacy withdraw proof generation failed. Check proverEndpoint and run clairveil-proverd with spend artifacts: ${error.message}",
                error
            )
        }
        val tx = evmClient.submitWithdraw(WithdrawSubmitRequest(payload = payload, proofBytes = proof.proofBytes))
        return ClairveilEvmWithdrawResult(
            tx = tx,
            payload = payload,
            commitment = selected.commitment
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

    private suspend fun spendableWithMerkle(scannedNotes: List<ClairveilEvmRecoveredNote>): List<SpendableNote> {
        return scannedNotes
            .filter { it.spendable() && it.note.assetId == AssetId(config.evm.denom) }
            .map { note ->
                SpendableNote(
                    note = note.note,
                    commitment = note.commitment,
                    merklePath = merklePath(note.commitment),
                    nullifier = note.nullifier
                )
            }
    }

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
