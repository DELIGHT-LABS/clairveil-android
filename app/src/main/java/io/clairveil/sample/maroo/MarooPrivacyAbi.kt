package io.clairveil.sample.maroo

import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditAuthorizationV2
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32
import io.clairveil.evm.address.ClairveilEvmAddressCodec
import io.clairveil.evm.config.EvmPrivacyDeployment
import io.clairveil.evm.rpc.EvmCall
import io.clairveil.evm.transaction.v2.EvmV2AbiAdapter
import io.clairveil.prover.v2.VerifiedAuditProof
import org.bouncycastle.crypto.digests.KeccakDigest
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Direct IPrivacy calls as published in @maroo-chain/contracts 0.1.0. */
internal class MarooPrivacyAbi private constructor(val asset: AssetId, evmChainId: Long, chain: String) : EvmV2AbiAdapter {
    override val abiId = "@maroo-chain/contracts@0.1.0/IPrivacy"
    val deployment = EvmPrivacyDeployment(
        evmChainId,
        chain,
        "0x100000000000000000000000000000000000000b",
        abiId,
        asset.toFieldBytes()
    )
    companion object {
        val testnet = MarooPrivacyAbi(AssetId("atokrw"), 450815L, "maroo-testnet-1")
        val local = MarooPrivacyAbi(AssetId("aokrw"), 815L, "maroo-1")
        private const val OUTPUT = "(bytes,bytes,bytes,uint32,uint32,bytes,bytes,bytes,bytes,bytes)"
        private const val AUDIT = "(bytes,uint64,bytes)"
        private const val TRANSFER = "(bytes,bytes,bytes[],$OUTPUT[],uint64,$AUDIT)"
    }

    override fun encode(verified: VerifiedAuditProof, sender: String): EvmCall {
        require(verified.snapshot.runtime.trust.chainId == deployment.privacyChainId) { "Proof belongs to another network" }
        return directCall(verified.intent, verified.audit, verified.proof, sender)
    }

    internal fun directCall(intent: AuditProofIntent, authorization: AuditAuthorizationV2, proof: ByteArray, sender: String): EvmCall {
        val payer = ClairveilEvmAddressCodec.evmAddressBytes(sender)
        require(
            authorization.envelope.kind == intent.kind && authorization.envelope.inputCount == intent.nullifiers.size &&
                authorization.envelope.outputCount == intent.outputs.size
        ) { "Audit envelope does not match the request" }
        val audit = tuple(bytes(authorization.keyId), number(authorization.epoch), bytes(authorization.envelope.toByteArray()))
        val expiry = number(intent.expiresAtUnix)
        val signature: String
        val request: Value
        var value = "0"
        when (intent.kind) {
            AuditKind.DEPOSIT -> {
                require(intent.principal.contentEquals(payer) && intent.publicAsset == deployment.nativeAsset)
                value = requireNotNull(intent.publicAmount).value.toString()
                signature = "deposit(($OUTPUT,bytes,uint64,$AUDIT))"
                request = tuple(output(intent.outputs.single()), bytes(proof), expiry, audit)
            }
            AuditKind.WITHDRAW -> {
                require(intent.publicAsset == deployment.nativeAsset)
                signature = "withdraw((bytes,bytes,bytes,string,address,uint64,$AUDIT))"
                request = tuple(
                    bytes(proof),
                    bytes(intent.merkleRoot),
                    bytes(intent.nullifiers.single()),
                    coin(intent),
                    address(intent.principal),
                    expiry,
                    audit
                )
            }
            AuditKind.TRANSFER, AuditKind.BATCH_TRANSFER -> {
                val method = if (intent.kind == AuditKind.TRANSFER) "transfer" else "singleProofBatchTransfer"
                signature = "$method($TRANSFER)"
                request = tuple(
                    bytes(proof),
                    bytes(intent.merkleRoot),
                    array(intent.nullifiers.map { bytes(it) }),
                    array(intent.outputs.map(::output)),
                    expiry,
                    audit
                )
            }
        }
        return EvmCall(deployment.address, value, hash(signature.encodeToByteArray()).copyOf(4) + arguments(listOf(request)))
    }

    override fun validateSimulation(response: ByteArray) {
        require(response.contentEquals(number(1).data)) { "Maroo IPrivacy did not return ABI true" }
    }

    override fun validateReceipt(verified: VerifiedAuditProof, sender: String, call: EvmCall, result: TxResult) {
        val expected = encode(verified, sender)
        require(call.to.equals(expected.to, true) && call.valueWei == expected.valueWei && call.data.contentEquals(expected.data))
        validateEvent(verified.intent, sender, call, result)
    }

    internal fun validateEvent(intent: AuditProofIntent, sender: String, call: EvmCall, result: TxResult) {
        val receipt = JSONObject(requireNotNull(result.rawResponse))
        require(receipt.getString("status") == "0x1" && receipt.getString("transactionHash").equals(result.txHash, true))
        require(receipt.getString("from").equals(sender, true) && receipt.getString("to").equals(deployment.address, true))
        validateExpectedEvent(expectedEvent(intent, sender, call), receipt)
    }

    internal fun expectedEvent(intent: AuditProofIntent, sender: String, call: EvmCall): JSONObject {
        val payer = address(ClairveilEvmAddressCodec.evmAddressBytes(sender)).data
        val indexed = mutableListOf(payer, payer)
        val signature: String
        val data = when (intent.kind) {
            AuditKind.DEPOSIT -> {
                signature = "PrivacyDeposit(address,address,string,bytes)"
                listOf(coin(intent), bytes(intent.outputs.single().commitment))
            }
            AuditKind.WITHDRAW -> {
                signature = "PrivacyWithdraw(address,address,address,string)"
                indexed += address(intent.principal).data
                listOf(coin(intent))
            }
            AuditKind.TRANSFER -> {
                signature = "PrivacyTransfer(address,address,bytes)"
                listOf(bytes(intent.merkleRoot))
            }
            AuditKind.BATCH_TRANSFER -> {
                signature = "PrivacySingleProofBatchTransfer(address,address,bytes32,bytes,uint8,uint8)"
                indexed += hash(call.data)
                listOf(bytes(intent.merkleRoot), number(intent.nullifiers.size.toLong()), number(intent.outputs.size.toLong()))
            }
        }
        val topics = (listOf(hash(signature.encodeToByteArray())) + indexed).map { "0x" + Hex.encode(it) }
        return JSONObject().put("topics", JSONArray(topics)).put("data", "0x" + Hex.encode(arguments(data)))
    }

    internal fun validateExpectedEvent(expected: JSONObject, receipt: JSONObject) {
        val topics = expected.getJSONArray("topics")
        val logs = receipt.getJSONArray("logs")
        val event = (0 until logs.length()).map(logs::getJSONObject).singleOrNull {
            it.optString("address").equals(deployment.address, true) &&
                it.optJSONArray("topics")?.optString(0).equals(topics.getString(0), true)
        }
        requireNotNull(event) { "Expected one matching Maroo privacy event" }
        val observed = event.getJSONArray("topics")
        require(
            (!event.has("removed") || event.get("removed") == false) && observed.length() == topics.length() &&
                (0 until topics.length()).all { observed.getString(it).equals(topics.getString(it), true) } &&
                event.getString("data").equals(expected.getString("data"), true)
        ) { "Maroo event differs from the verified effects" }
    }

    private fun coin(intent: AuditProofIntent) = bytes((requireNotNull(intent.publicAmount).value.toString() + asset.value).encodeToByteArray())
    private fun output(effect: V2OutputEffect) = tuple(
        bytes(effect.commitment), bytes(effect.ciphertext), bytes(effect.viewTag),
        number(effect.userPrivacyPolicy.toLong()), number(effect.userDisclosureMode.wireValue.toLong()),
        bytes(effect.userDisclosureDigest), bytes(effect.userDisclosureTargetPubKey), bytes(effect.userDisclosurePayload),
        bytes(effect.selfFullDisclosureDigest), bytes(effect.selfViewDisclosurePayload)
    )

    private data class Value(val data: ByteArray, val dynamic: Boolean)
    private fun number(n: Long) = number(BigInteger.valueOf(n))
    private fun number(n: BigInteger): Value {
        require(n.signum() >= 0 && n.bitLength() <= 64)
        val raw = n.toByteArray()
        return Value(ByteArray(32 - raw.size) + raw, false)
    }
    private fun address(raw: ByteArray): Value {
        require(raw.size == 20)
        return Value(ByteArray(12) + raw, false)
    }
    private fun bytes(value: Bytes32?) = bytes(value?.toByteArray() ?: ByteArray(0))
    private fun bytes(raw: ByteArray) = Value(number(raw.size.toLong()).data + raw + ByteArray((32 - raw.size % 32) % 32), true)
    private fun tuple(vararg values: Value) = Value(arguments(values.toList()), true)
    private fun array(values: List<Value>) = Value(number(values.size.toLong()).data + arguments(values), true)

    // All static fields in this ABI occupy one word. Array offsets start immediately after the count.
    private fun arguments(values: List<Value>): ByteArray {
        val head = ByteArrayOutputStream()
        val tail = ByteArrayOutputStream()
        for (value in values) {
            if (value.dynamic) {
                head.write(number(32L * values.size + tail.size()).data)
                tail.write(value.data)
            } else {
                head.write(value.data)
            }
        }
        tail.writeTo(head)
        return head.toByteArray()
    }

    private fun hash(data: ByteArray): ByteArray {
        val digest = KeccakDigest(256)
        digest.update(data, 0, data.size)
        return ByteArray(32).also { digest.doFinal(it, 0) }
    }
}
