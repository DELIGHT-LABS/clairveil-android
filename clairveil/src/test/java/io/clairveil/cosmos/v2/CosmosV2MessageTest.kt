package io.clairveil.cosmos.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32
import io.clairveil.cosmos.account.CosmosAccountInfo
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.transaction.CosmosProto
import io.clairveil.cosmos.transaction.CosmosUnsignedTx
import io.clairveil.cosmos.transaction.ProtobufCosmosTxEncoder
import io.clairveil.cosmos.transaction.v2.CosmosV2MessageBuilder
import io.clairveil.cosmos.transaction.v2.CosmosV2MessageCodec
import io.clairveil.support.V2ProofFixture
import io.clairveil.support.verified
import kotlinx.coroutines.runBlocking
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class CosmosV2MessageTest {
    private val config = ClairveilCosmosConfig("https://query.example.invalid", chainId = "fixture-chain-1", feeAmount = "1uclair", accountPrefix = "clair", denom = "uclair", gasLimit = 300_000)
    private fun fixture(): JSONObject = JSONObject(requireNotNull(javaClass.getResourceAsStream("/conformance/privacy_cosmos_v2_go_v0_6_1.json")).bufferedReader().use { it.readText() })

    @Test
    fun allFourMessagesSignDocsAndSignedFramesMatchTaggedGoProtobufExactly(): Unit = runBlocking {
        val f = V2ProofFixture()
        val vectors = fixture().getJSONArray("cases")
        val encoder = ProtobufCosmosTxEncoder()
        for (kind in AuditKind.entries) {
            val c = vectors.getJSONObject(kind.wireValue - 1)
            val verified = f.verified(kind)
            val creator = c.getString("creator")
            val message = CosmosV2MessageBuilder(config).build(verified, creator)
            assertEquals(c.getString("type_url"), message.typeUrl)
            assertEquals(c.getString("recipient").takeIf { it.isNotEmpty() }, message.recipient)
            assertEquals(c.getString("message_hex"), Hex.encode(CosmosV2MessageCodec.encode(message)))
            val request = encoder.buildSignRequest(
                CosmosUnsignedTx(creator, CosmosAccountInfo(creator, 7, 3), listOf(message), "1uclair", 300000, "v2 fixture"),
                byteArrayOf(2) + ByteArray(32) { 0x11 },
                "fixture-chain-1"
            )
            assertEquals(c.getString("body_hex"), Hex.encode(request.bodyBytes))
            assertEquals(c.getString("auth_hex"), Hex.encode(request.authInfoBytes))
            assertEquals(c.getString("sign_doc_hex"), Hex.encode(request.signDocBytes))
            assertEquals(c.getString("tx_raw_hex"), Hex.encode(encoder.buildSignedTx(request, ByteArray(64) { 0x33 }).txRawBytes))
        }
        // Wire-only vector: optional payloads are synthetic, not semantically valid disclosures.
        val output = fixture().getJSONObject("populated_output")
        fun bytes(name: String): ByteArray = Base64.decode(output.getString(name))
        val effect = V2OutputEffect(
            Bytes32.from(bytes("commitment")), bytes("ciphertext"), bytes("view_tag"), output.getInt("user_privacy_policy"),
            UserDisclosureMode.fromWireValue(output.getInt("user_disclosure_mode")), Bytes32.from(bytes("user_disclosure_digest")),
            bytes("user_disclosure_target_pubkey"), bytes("user_disclosure_payload"), Bytes32.from(bytes("self_full_disclosure_digest")),
            bytes("self_view_disclosure_payload")
        )
        assertEquals(fixture().getString("populated_output_hex"), Hex.encode(CosmosV2MessageCodec.encodeOutput(effect)))
    }

    @Test
    fun auditEpochUsesTheEntireUnsigned64BitRangeWithoutNarrowing(): Unit = runBlocking {
        val f = V2ProofFixture()
        val proof = f.verified(AuditKind.DEPOSIT)
        val encoded = CosmosProto.message(
            CosmosProto.bytes(1, proof.audit.keyId.toByteArray()),
            CosmosProto.uint64(2, BigInteger.ONE.shiftLeft(64) - BigInteger.ONE),
            CosmosProto.bytes(3, proof.audit.envelope.toByteArray())
        )
        assertEquals(fixture().getString("epoch_max_audit_hex"), Hex.encode(encoded))
        assertThrows(Exception::class.java) { CosmosProto.uint64(2, BigInteger.ONE.shiftLeft(64)) }
        assertThrows(Exception::class.java) { CosmosProto.uint64(2, BigInteger.valueOf(-1)) }
    }

    @Test
    fun depositCannotReplaceTheProofPrincipalAndWithdrawNeverUsesThePayerAsRecipient(): Unit = runBlocking {
        val f = V2ProofFixture()
        val creator = Bech32.encode("clair", ByteArray(20) { 0x31 })
        val relayer = Bech32.encode("clair", ByteArray(20) { 0x62 })
        val builder = CosmosV2MessageBuilder(config)
        val deposit = f.verified(AuditKind.DEPOSIT)
        assertThrows(Exception::class.java) { builder.build(deposit, relayer) }
        assertThrows(Exception::class.java) { builder.build(deposit, creator.uppercase()) }
        assertThrows(Exception::class.java) { builder.build(deposit, Bech32.encode("other", ByteArray(20) { 0x31 })) }
        val withdraw = builder.build(f.verified(AuditKind.WITHDRAW), relayer)
        assertEquals(relayer, withdraw.creator)
        assertEquals(creator, withdraw.recipient)
        assertEquals("18446744073709551616uclair", withdraw.amount)
        val original = CosmosV2MessageCodec.encode(withdraw)
        withdraw.verified.proof.fill(9)
        withdraw.verified.audit.envelope.nonce.fill(9)
        assertArrayEquals(original, CosmosV2MessageCodec.encode(withdraw))
    }

    @Test
    fun anotherChainOrPublicDenomCannotBeEncodedWithTheSameProof(): Unit = runBlocking {
        val f = V2ProofFixture()
        val proof = f.verified(AuditKind.DEPOSIT)
        val creator = Bech32.encode("clair", ByteArray(20) { 0x31 })
        assertThrows(Exception::class.java) { CosmosV2MessageBuilder(config.copy(chainId = "another-chain")).build(proof, creator) }
        assertThrows(Exception::class.java) { CosmosV2MessageBuilder(config.copy(denom = "uother")).build(proof, creator) }
        assertThrows(Exception::class.java) { CosmosV2MessageBuilder(config.copy(denom = " uclair")) }
        assertThrows(Exception::class.java) { CosmosV2MessageBuilder(config.copy(accountPrefix = "CLAIR")) }
    }
}
