package io.clairveil.core.v2

import io.clairveil.core.audit.v2.AuditCipherRoot
import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.audit.v2.AuditEncryption
import io.clairveil.core.audit.v2.AuditEnvelopeV2
import io.clairveil.core.audit.v2.AuditFieldCipher
import io.clairveil.core.audit.v2.AuditFieldConstants
import io.clairveil.core.audit.v2.AuditKeyV2
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.types.Bytes32
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class AuditFieldCipherTest {
    private val cipher = AuditFieldCipher.developmentJvm()
    private fun fields(array: JSONArray): List<Bytes32> = (0 until array.length()).map {
        Bytes32.from(V2Encoding.field(BigInteger(array.get(it).toString())))
    }
    private fun fixture(name: String): JSONObject = JSONObject(
        requireNotNull(
            javaClass.getResourceAsStream(
                "/conformance/audit_v2/final_" + name + ".json"
            )
        ).bufferedReader().use { it.readText() }
    )
    private fun context(json: JSONObject, kind: AuditKind): AuditContextV2 = AuditContextV2(kind, fields(json.getJSONArray("T")).subList(3, 24))
    private fun root(json: JSONObject): AuditCipherRoot = fields(json.getJSONArray("root")).let { AuditCipherRoot(it[0], it[1]) }

    @Test
    fun allFourFrozenGoVectorsMatchEncryptionRootsAndDecryptionExactly() {
        val cases = listOf(
            "deposit" to AuditKind.DEPOSIT,
            "spend" to AuditKind.WITHDRAW,
            "join" to AuditKind.TRANSFER,
            "batch" to AuditKind.BATCH_TRANSFER
        )
        for ((name, kind) in cases) {
            val json = fixture(name)
            val context = context(json, kind)
            val nonce = BigInteger(json.getJSONArray("T").get(24).toString()).let { V2Encoding.field(it).copyOfRange(16, 32) }
            val expected = Hex.decode(json.getString("envelope_hex"))
            val frame = AuditEnvelopeV2.parse(kind, context.inputCount, context.outputCount, expected)
            assertArrayEquals(expected, frame.toByteArray())
            assertEquals(root(json), AuditFieldCipher.computeRoot(context, frame))
            AuditPlaintext(kind, fields(json.getJSONArray("plain"))).use { plain ->
                cipher.encryptDeterministic(context, plain, BigInteger.valueOf(101), nonce).use { encrypted ->
                    assertArrayEquals(name, expected, encrypted.envelope.toByteArray())
                    assertEquals(root(json), encrypted.root)
                    encrypted.authorization(context).validate(context)
                }
            }
            cipher.decrypt(context, frame, root(json), SecretBytes32.from(V2Encoding.field(BigInteger.valueOf(37)))).use {
                assertEquals(fields(json.getJSONArray("plain")), it.exportFields())
            }
        }
    }

    @Test
    fun aBoundPublicRootCannotAuthorizeAnotherContextOrEnvelope() {
        val vector = fixture("join")
        val original = context(vector, AuditKind.TRANSFER)
        val envelope = AuditEnvelopeV2.parse(original.kind, original.inputCount, original.outputCount, Hex.decode(vector.getString("envelope_hex")))
        val expected = root(vector)
        val bound = AuditFieldCipher.computeRoot(original, envelope)
        assertEquals(expected, bound)
        assertSame(bound, AuditFieldCipher.computeRoot(original, envelope))
        val other = AuditContextV2(
            original.kind,
            original.publicInputs.toMutableList().apply {
                this[7] = Bytes32.from(V2Encoding.field(V2Encoding.field(this[7].toByteArray()) + BigInteger.ONE))
            }
        )
        assertNotEquals(bound, AuditFieldCipher.computeRoot(other, envelope))
        assertThrows(IllegalArgumentException::class.java) { AuditEncryption.fromProvider(other, envelope, bound, ByteArray(32)) }
        val changedBytes = envelope.toByteArray().apply { this[32] = (this[32].toInt() xor 1).toByte() }
        val changedEnvelope = AuditEnvelopeV2.parse(original.kind, original.inputCount, original.outputCount, changedBytes)
        assertThrows(IllegalArgumentException::class.java) { AuditEncryption.fromProvider(original, changedEnvelope, bound, ByteArray(32)) }
        assertEquals(expected, AuditFieldCipher.computeRoot(original, envelope))
    }

    @Test
    fun pinnedPoseidonConstantsMatchUpstreamHashes() {
        fun hash(values: List<BigInteger>): String = Hex.encode(CryptoPrimitives.sha256(values.flatMap { V2Encoding.field(it).toList() }.toByteArray()))
        assertEquals("798b5a6caa6424ba671230365e197d380a329f84eb153d750ddc03aaeebdb92d", hash(AuditFieldConstants.roundConstants))
        assertEquals("7c7361d62619ba864102ab0fce835e3ff5ae264cc6e4e347cf1bf9f68b38d47c", hash(AuditFieldConstants.tags))
    }

    @Test
    fun tamperingFailsEvenIfCallerRecomputesPublicCipherRoot() {
        val json = fixture("deposit")
        val context = context(json, AuditKind.DEPOSIT)
        val raw = Hex.decode(json.getString("envelope_hex"))
        val key = SecretBytes32.from(V2Encoding.field(BigInteger.valueOf(37)))
        for (offset in listOf(47, 143, raw.lastIndex)) {
            val changed = raw.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            val envelope = AuditEnvelopeV2.parse(context.kind, 0, 1, changed)
            assertThrows(ClairveilException::class.java) {
                cipher.decrypt(context, envelope, AuditFieldCipher.computeRoot(context, envelope), key)
            }
        }
        val frame = AuditEnvelopeV2.parse(context.kind, 0, 1, raw)
        assertThrows(ClairveilException::class.java) { cipher.decrypt(context, frame, root(json), SecretBytes32.from(V2Encoding.field(BigInteger.ONE))) }
        val changedPI = context.publicInputs.toMutableList().also { it[7] = Bytes32.from(V2Encoding.field(BigInteger.valueOf(2000000001))) }
        val otherContext = AuditContextV2(context.kind, changedPI)
        assertThrows(ClairveilException::class.java) { cipher.decrypt(otherContext, frame, AuditFieldCipher.computeRoot(otherContext, frame), key) }
    }

    @Test
    fun rejectsNoncanonicalHeadersFieldsPointsAndCounts() {
        val raw = Hex.decode(fixture("deposit").getString("envelope_hex"))
        for (offset in listOf(0, 17, 19, 20, 21, 22, 23, 31)) {
            val changed = raw.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            assertThrows(IllegalArgumentException::class.java) { AuditEnvelopeV2.parse(AuditKind.DEPOSIT, 0, 1, changed) }
        }
        assertThrows(IllegalArgumentException::class.java) { AuditEnvelopeV2.parse(AuditKind.DEPOSIT, 0, 1, raw + 0) }
        val invalidField = raw.copyOf().also { V2Encoding.modulus.toByteArray().copyInto(it, 112) }
        assertThrows(IllegalArgumentException::class.java) { AuditEnvelopeV2.parse(AuditKind.DEPOSIT, 0, 1, invalidField) }
        assertThrows(Exception::class.java) { AuditKeyV2.fromPoint64(ByteArray(64).also { it[63] = 1 }) }
        assertThrows(Exception::class.java) { AuditKeyV2.fromPoint64(ByteArray(64)) }
        assertThrows(IllegalArgumentException::class.java) { AuditKind.BATCH_TRANSFER.validateCounts(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { AuditKind.BATCH_TRANSFER.validateCounts(1, 33) }
    }

    @Test
    fun freshEncryptionAndExplicitSecretLifetimes() {
        val json = fixture("deposit")
        val context = context(json, AuditKind.DEPOSIT)
        val plain = AuditPlaintext(context.kind, fields(json.getJSONArray("plain")))
        val first = cipher.encrypt(context, plain)
        val second = cipher.encrypt(context, plain)
        val changedPI = context.publicInputs.toMutableList().also { it[7] = Bytes32.from(V2Encoding.field(BigInteger.valueOf(2000000001))) }
        assertThrows(IllegalArgumentException::class.java) { first.authorization(AuditContextV2(context.kind, changedPI)) }
        assertNotEquals(first.root, second.root)
        assertNotEquals(Hex.encode(first.envelope.nonce), Hex.encode(second.envelope.nonce))
        assertEquals("AuditPlaintext(<redacted>)", plain.toString())
        plain.close()
        assertThrows(IllegalStateException::class.java) { plain.exportFields() }
        first.close()
        second.close()
        assertThrows(IllegalStateException::class.java) { first.exportWitnessScalar() }
    }

    @Test
    fun networkIdentityBindsGenesisAndChainAndRejectsAmbiguousNames() {
        val zero = Bytes32.from(ByteArray(32))
        val one = Bytes32.from(ByteArray(32).also { it[31] = 1 })
        assertNotEquals(AuditContextV2.networkDigest("chain", zero), AuditContextV2.networkDigest("chain", one))
        assertNotEquals(AuditContextV2.networkDigest("chain", zero), AuditContextV2.networkDigest("other", zero))
        assertThrows(IllegalArgumentException::class.java) { AuditContextV2.networkDigest("chain\n", zero) }
        assertThrows(IllegalArgumentException::class.java) { AuditContextV2.networkDigest("", zero) }
    }

    @Test
    fun contextWidthsKeyIdentityAndProviderRootCannotBeForged() {
        val json = fixture("deposit")
        val context = context(json, AuditKind.DEPOSIT)
        val frame = AuditEnvelopeV2.parse(context.kind, 0, 1, Hex.decode(json.getString("envelope_hex")))
        for ((index, value) in listOf(
            0 to BigInteger.ONE.shiftLeft(128),
            4 to BigInteger.ZERO,
            7 to BigInteger.ONE.shiftLeft(64),
            9 to BigInteger.ONE
        )) {
            val changed = context.publicInputs.toMutableList().also { it[index] = Bytes32.from(V2Encoding.field(value)) }
            assertThrows(IllegalArgumentException::class.java) { AuditContextV2(context.kind, changed) }
        }
        val wrongId = context.publicInputs.toMutableList().also { it[2] = Bytes32.from(ByteArray(32)) }
        assertThrows(IllegalArgumentException::class.java) { AuditContextV2(context.kind, wrongId) }
        assertThrows(IllegalArgumentException::class.java) {
            AuditEncryption.fromProvider(context, frame, AuditCipherRoot(Bytes32.from(ByteArray(32)), Bytes32.from(ByteArray(32))), ByteArray(32))
        }
        assertThrows(IllegalArgumentException::class.java) { AuditEncryption.fromProvider(context, frame, root(json), ByteArray(31)) }
    }
}
