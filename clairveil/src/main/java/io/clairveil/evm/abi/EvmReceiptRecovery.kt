package io.clairveil.evm.abi

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.transaction.MinedRevertEvidence
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.evm.address.ClairveilEvmAddressCodec
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest

private val HASH = Regex("0x[0-9a-fA-F]{64}")
private val QUANTITY = Regex("0x(0|[1-9a-fA-F][0-9a-fA-F]{0,63})")

/** Inspect the receipt for the retained signed hash. Missing means pending/unknown, not failed. Wrong identity is rejected. */
public fun RecoverableEvmV2AbiAdapter.inspectReceipt(hash: String, payer: String, expected: EvmPrivacyEvent?, receipt: JSONObject?): EvmPrivacyReceipt? =
    receipt?.let { inspectMined(hash, payer, expected, it, relayed = false) }

/** Prefer matching evidence from submit; otherwise re-read the signed hash. Never retry a broadcast. */
public suspend fun RecoverableEvmV2AbiAdapter.recoverDirectSubmission(
    hash: String,
    payer: String,
    expected: EvmPrivacyEvent?,
    submitted: TxResult?,
    lookup: suspend (String) -> JSONObject?
): EvmPrivacyReceipt? {
    require(HASH.matches(hash))
    val returned = recoveryEvidence {
        submitted?.takeIf { it.txHash.equals(hash, true) }?.rawResponse?.let { raw ->
            inspectReceipt(hash, payer, expected, JSONObject(raw))?.takeIf { it.height == submitted.heightOrBlock }
        }
    }
    if (returned != null && returned.status != EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED) return returned
    return recoveryEvidence { inspectReceipt(hash, payer, expected, lookup(hash)) } ?: returned
}

private inline fun <T> recoveryEvidence(block: () -> T?): T? = try { block() } catch (e: CancellationException) {
    throw e
} catch (_: Exception) { null }

/** Persist alongside the expected event before handing off; never trust an expectation returned by the relayer. */
public fun RecoverableEvmV2AbiAdapter.withdrawalCallDigest(proof: VerifiedAuditProof, payer: String): Bytes32 {
    require(proof.intent.kind == AuditKind.WITHDRAW) { "Only withdrawals can be relayed" }
    require(proof.snapshot.runtime.trust.chainId == deployment.privacyChainId)
    ClairveilEvmAddressCodec.evmAddressBytes(payer)
    val call = encode(proof, payer)
    require(call.to.equals(deployment.address, true) && call.valueWei == "0" && isWithdrawalCall(call.data)) { "Invalid relay withdrawal call" }
    return callDigest(call.data)
}

/** Both RPC results must be looked up by the same returned hash. A matching amount and recipient alone do not identify a withdrawal. */
public fun RecoverableEvmV2AbiAdapter.inspectRelayedWithdrawalReceipt(
    hash: String,
    payer: String,
    expected: EvmPrivacyEvent?,
    expectedCallDigest: Bytes32,
    receipt: JSONObject?,
    transactionInput: ByteArray?
): EvmPrivacyReceipt? {
    require(HASH.matches(hash))
    if (receipt == null || transactionInput == null) return null
    require(isWithdrawalCall(transactionInput)) { "Not a withdrawal for this deployment" }
    require(callDigest(transactionInput) == expectedCallDigest) { "Withdrawal calldata differs from the approved handoff" }
    val withdrawal = expected?.takeIf { recoveryEvidence { isWithdrawalEvent(it) } == true }
    return inspectMined(hash, payer, withdrawal, receipt, relayed = true)
}

internal fun callDigest(bytes: ByteArray): Bytes32 = Bytes32.from(MessageDigest.getInstance("SHA-256").digest(bytes))

private fun RecoverableEvmV2AbiAdapter.inspectMined(hash: String, payer: String, expected: EvmPrivacyEvent?, receipt: JSONObject, relayed: Boolean): EvmPrivacyReceipt {
    require(HASH.matches(hash) && receipt.getString("transactionHash").equals(hash, true)) { "Receipt transaction hash mismatch" }
    ClairveilEvmAddressCodec.evmAddressBytes(payer)
    require(receipt.getString("from").equals(payer, true) && receipt.getString("to").equals(deployment.address, true)) { "Receipt payer or destination mismatch" }
    val block = receipt.getString("blockNumber")
    require(QUANTITY.matches(block))
    val height = block.substring(2).toLong(16)
    require(height > 0)
    val status = when (receipt.getString("status")) {
        "0x0" -> EvmPrivacyReceipt.Status.REVERTED
        "0x1" -> if (expected != null && matchesEvent(expected, payer, TxResult(hash, height, receipt.toString()))) {
            EvmPrivacyReceipt.Status.CONFIRMED
        } else {
            EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED
        }
        else -> throw IllegalArgumentException("Invalid EVM receipt status")
    }
    val revert = if (!relayed && status == EvmPrivacyReceipt.Status.REVERTED) MinedRevertEvidence(deployment.privacyChainId, hash, height) else null
    return EvmPrivacyReceipt(hash, height, status, receiptFeeWei(receipt), revert)
}

private fun RecoverableEvmV2AbiAdapter.matchesEvent(expected: EvmPrivacyEvent, payer: String, result: TxResult): Boolean =
    recoveryEvidence {
        validateRecoveredReceipt(expected, payer, result)
        true
    } == true

/** Actual execution gas fee, not an estimate. Missing or malformed fields do not imply a zero fee. */
public fun receiptFeeWei(receipt: JSONObject): BigInteger? {
    fun quantity(name: String) = receipt.optString(name).takeIf { QUANTITY.matches(it) }?.substring(2)?.toBigInteger(16)
    return (quantity("gasUsed") ?: return null) * (quantity("effectiveGasPrice") ?: return null)
}
