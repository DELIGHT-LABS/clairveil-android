package io.clairveil.evm.abi

import io.clairveil.core.amount.Amount128
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditAuthorizationV2
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.proof.v2.AuditProofIntent
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32
import io.clairveil.evm.rpc.EvmCall
import org.bouncycastle.jcajce.provider.digest.Keccak
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest

class IPrivacyV2AbiTest {
    private val abi = IPrivacyV2Abi(123, "fixture-network", "0x" + "aa".repeat(20), AssetId("atokrw"))
    private val fixture = JSONObject(requireNotNull(javaClass.getResourceAsStream("/maroo/local-deposit.json")).bufferedReader().use { it.readText() })
    private val sender = fixture.getString("sender")
    private val txHash = "0x" + "ab".repeat(32)
    private fun blob(name: String) = Hex.decode(fixture.getString(name))
    private fun field(n: Int) = Bytes32.from(ByteArray(32).also { it[31] = n.toByte() })
    private val deposit = AuditProofIntent(
        AuditKind.DEPOSIT,
        fixture.getLong("expires_at"),
        outputs = listOf(V2OutputEffect(Bytes32.from(blob("commitment")), blob("ciphertext"))),
        publicAmount = Amount128.parse(fixture.getString("amount")),
        publicAsset = abi.deployment.nativeAsset,
        principal = Hex.decode(sender)
    )

    private fun call(intent: AuditProofIntent) = with(intent) {
        val envelope = blob("envelope").copyOf(kind.envelopeSize)
        envelope[20] = kind.wireValue.toByte()
        envelope[21] = nullifiers.size.toByte()
        envelope[22] = outputs.size.toByte()
        val audit = AuditAuthorizationV2(
            Bytes32.from(blob("key_id")),
            BigInteger.valueOf(fixture.getLong("epoch")),
            AuditEnvelopeV2.parse(kind, nullifiers.size, outputs.size, envelope)
        )
        abi.directCall(this, audit, blob("proof"), sender)
    }

    @Test fun depositCalldataMatchesIndependentAbiVector() {
        val encoded = call(deposit)
        assertEquals(abi.deployment.address, encoded.to)
        assertEquals(fixture.getString("amount"), encoded.valueWei)
        assertEquals("27d9a888", Hex.encode(encoded.data.copyOf(4)))
        val hints = requireNotNull(abi.decodeHistoryHints(Hex.encode(encoded.data)))
        assertEquals(AuditKind.DEPOSIT, hints.kind)
        assertEquals(setOf(deposit.outputs.single().commitment), hints.commitments)
        assertEquals(emptySet<Bytes32>(), hints.nullifiers)
        val digest = Hex.encode(MessageDigest.getInstance("SHA-256").digest(encoded.data))
        assertEquals(fixture.getString("input_sha256"), digest)
    }

    @Test fun requiresExactDepositReceiptAndCanonicalBoolean() {
        val payer = "0x" + sender.drop(2).lowercase().padStart(64, '0')
        val topics = JSONArray(listOf(fixture.getString("event_topic"), payer, payer))
        val event = JSONObject().put("address", abi.deployment.address).put("topics", topics).put("data", fixture.getString("event_data"))
        val logs = JSONArray().put(event)
        val receipt = JSONObject().put("status", "0x1").put("from", sender).put("to", abi.deployment.address)
            .put("blockNumber", "0x2a").put("transactionHash", txHash).put("logs", logs)
        val encoded = call(deposit)
        fun validate() = abi.validateRecoveredReceipt(abi.expectedEvent(deposit, sender, encoded), sender, TxResult(txHash, 42L, receipt.toString()))
        validate()
        for ((key, value) in mapOf("transactionHash" to "0x" + "cd".repeat(32), "blockNumber" to "0x2b", "from" to abi.deployment.address, "to" to sender, "status" to "0x0")) {
            val original = receipt.getString(key)
            receipt.put(key, value)
            assertThrows(IllegalArgumentException::class.java, ::validate)
            receipt.put(key, original)
        }
        val expected = abi.expectedEvent(deposit, sender, encoded)
        for ((index, replacement) in listOf(0 to "0x" + "00".repeat(32), 2 to "0x" + "01".repeat(32))) {
            val altered = EvmPrivacyEvent(expected.topics.toMutableList().also { it[index] = replacement }, expected.data)
            assertThrows(IllegalArgumentException::class.java) { abi.validateRecoveredReceipt(altered, sender, TxResult(txHash, 42L, receipt.toString())) }
        }
        event.put("removed", true)
        assertThrows(IllegalArgumentException::class.java, ::validate)
        event.put("removed", false).put("data", "0x")
        assertThrows(IllegalArgumentException::class.java, ::validate)
        event.put("data", fixture.getString("event_data"))
        logs.put(event)
        assertThrows(IllegalArgumentException::class.java, ::validate)
        val one = ByteArray(32).also { it[31] = 1 }
        abi.validateSimulation(one)
        listOf(ByteArray(32), byteArrayOf(1), one + 0, ByteArray(32).also { it[31] = 2 }).forEach {
            assertThrows(IllegalArgumentException::class.java) { abi.validateSimulation(it) }
        }
    }

    // Independently read Solidity offsets. Array element offsets are relative to the first element head.
    private fun ByteArray.word(pos: Int) = BigInteger(1, copyOfRange(pos, pos + 32)).intValueExact()
    private fun ByteArray.child(base: Int, field: Int) = base + word(base + 32 * field)
    private fun ByteArray.bytesAt(base: Int, field: Int): ByteArray {
        val pos = child(base, field)
        return copyOfRange(pos + 32, pos + 32 + word(pos))
    }

    @Test fun transferAndSingleProofBatchEncodeAllInputsAndOutputTuples() {
        val ciphertext = V2EncryptedEnvelope.wrap(V2EnvelopeKind.TRANSFER_NOTE, ByteArray(418)).toByteArray()
        val first = V2OutputEffect(field(3), ciphertext, byteArrayOf(1, 2), selfFullDisclosureDigest = field(5))
        for (kind in listOf(AuditKind.TRANSFER, AuditKind.BATCH_TRANSFER)) {
            val second = V2OutputEffect(
                field(4),
                ciphertext,
                byteArrayOf(3, 4),
                selfFullDisclosureDigest = if (kind == AuditKind.BATCH_TRANSFER) field(6) else null
            )
            val intent = AuditProofIntent(kind, 999, field(7), listOf(field(1), field(2)), listOf(first, second))
            val call = call(intent)
            assertEquals("0", call.valueWei)
            val data = call.data
            val hints = requireNotNull(abi.decodeHistoryHints(Hex.encode(data)))
            assertEquals(kind, hints.kind)
            assertEquals(intent.nullifiers.toSet(), hints.nullifiers)
            assertEquals(intent.outputs.map { it.commitment }.toSet(), hints.commitments)
            assertEquals(if (kind == AuditKind.TRANSFER) "a40767e4" else BATCH_SELECTOR, Hex.encode(data.copyOf(4)))
            val base = data.child(4, 0)
            assertArrayEquals(blob("proof"), data.bytesAt(base, 0))
            assertArrayEquals(field(7).toByteArray(), data.bytesAt(base, 1))
            val inputs = data.child(base, 2)
            val outputs = data.child(base, 3)
            assertEquals(2, data.word(inputs))
            assertEquals(2, data.word(outputs))
            intent.outputs.forEachIndexed { i, effect ->
                assertArrayEquals(intent.nullifiers[i].toByteArray(), data.bytesAt(inputs + 32, i))
                val output = data.child(outputs + 32, i)
                assertArrayEquals(effect.commitment.toByteArray(), data.bytesAt(output, 0))
                assertArrayEquals(ciphertext, data.bytesAt(output, 1))
                assertArrayEquals(effect.viewTag, data.bytesAt(output, 2))
                assertArrayEquals(effect.selfFullDisclosureDigest?.toByteArray() ?: ByteArray(0), data.bytesAt(output, 8))
            }
            assertEquals(999, data.word(base + 128))
            assertArrayEquals(blob("key_id"), data.bytesAt(data.child(base, 5), 0))
            val batch = kind == AuditKind.BATCH_TRANSFER
            val event = if (batch) {
                "PrivacySingleProofBatchTransfer(address,address,bytes32,bytes,uint8,uint8)"
            } else {
                "PrivacyTransfer(address,address,bytes)"
            }
            val indexed = if (batch) listOf(Keccak.Digest256().digest(data)) else emptyList()
            val head = if (batch) wordHex(96) + wordHex(2) + wordHex(2) else wordHex(32)
            testReceipt(intent, call, event, indexed, head + wordHex(32) + field(7).toHex())
        }
    }

    @Test fun withdrawalBindsNativeDenomAndRecipientIndependentlyOfPayer() {
        val recipient = ByteArray(20) { 7 }
        val intent = AuditProofIntent(
            AuditKind.WITHDRAW,
            999,
            field(7),
            listOf(field(1)),
            publicAmount = Amount128.parse("123"),
            publicAsset = abi.deployment.nativeAsset,
            principal = recipient
        )
        val call = call(intent)
        val data = call.data
        assertEquals("0", call.valueWei)
        val hints = requireNotNull(abi.decodeHistoryHints("0x" + Hex.encode(data)))
        assertEquals(AuditKind.WITHDRAW, hints.kind)
        assertEquals(intent.nullifiers.toSet(), hints.nullifiers)
        assertEquals(emptySet<Bytes32>(), hints.commitments)
        assertEquals(WITHDRAW_SELECTOR, Hex.encode(data.copyOf(4)))
        val base = data.child(4, 0)
        assertEquals("123atokrw", data.bytesAt(base, 3).decodeToString())
        assertArrayEquals(ByteArray(12) + recipient, data.copyOfRange(base + 128, base + 160))
        assertArrayEquals(field(1).toByteArray(), data.bytesAt(base, 2))
        val amount = "123atokrw".encodeToByteArray()
        testReceipt(
            intent,
            call,
            "PrivacyWithdraw(address,address,address,string)",
            listOf(ByteArray(12) + recipient),
            wordHex(32) + wordHex(amount.size) + Hex.encode(amount).padEnd(64, '0')
        )
    }

    @Test fun malformedOffsetAndUnrecognizedSelectorReturnNoHints() {
        val valid = call(deposit).data
        val wrongOffset = valid.copyOf().also { it[35] = 0x21 }
        val hugeOffset = valid.copyOf().also { it[4] = 0x7f }
        for (data in listOf(Hex.encode(wrongOffset), Hex.encode(hugeOffset), "01020304", "27d9a888" + "zz".repeat(32), "27d9a888" + "00".repeat(32))) {
            assertEquals(null, abi.decodeHistoryHints(data))
        }
    }

    private fun wordHex(n: Int) = n.toString(16).padStart(64, '0')
    private fun testReceipt(intent: AuditProofIntent, call: EvmCall, event: String, indexed: List<ByteArray>, data: String) {
        val payer = "0x" + sender.drop(2).lowercase().padStart(64, '0')
        val topics = JSONArray().put("0x" + Hex.encode(Keccak.Digest256().digest(event.encodeToByteArray()))).put(payer).put(payer)
        indexed.forEach { topics.put("0x" + Hex.encode(it)) }
        val log = JSONObject().put("topics", topics).put("address", abi.deployment.address).put("data", "0x$data")
        val receipt = JSONObject().put("status", "0x1").put("from", sender).put("to", abi.deployment.address)
            .put("blockNumber", "0x1").put("transactionHash", txHash).put("logs", JSONArray().put(log))
        fun validate() = abi.validateRecoveredReceipt(abi.expectedEvent(intent, sender, call), sender, TxResult(txHash, 1, receipt.toString()))
        validate()
        topics.put(topics.length() - 1, "0x" + "00".repeat(32))
        assertThrows(IllegalArgumentException::class.java, ::validate)
    }

    companion object {
        private const val BATCH_SELECTOR = "501d794b"
        private const val WITHDRAW_SELECTOR = "89b35e86"
    }
}
