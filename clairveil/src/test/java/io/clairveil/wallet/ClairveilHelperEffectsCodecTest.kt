package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.types.Bytes32
import io.clairveil.storage.PrivacyNoteScope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ClairveilHelperEffectsCodecTest {
    private val codec = ClairveilHelperEffectsCodec
    private val scope = PrivacyNoteScope("integration-α", "test-pool", "private-address", networkDigest = id(9))

    @Test fun depositRecordHasStableVersionOneBytes() {
        val effects = helper(deposit = true, scope = PrivacyNoteScope("c", "p", "w", networkDigest = id(9)), asset = AssetId("a"))
        val ciphertext = effects.recoveryOutputs.single().ciphertext
        val expected = Hex.decode("43564845010101000163000170000177000161") + id(9).toByteArray() +
            id(4).toByteArray() + id(4).toByteArray() + Hex.decode("0196") + ciphertext

        assertArrayEquals(expected, codec.encode(effects))
        assertEffects(effects, codec.decode(expected))
    }

    @Test fun roundTripPreservesScopeAndNonSortedProofOrderWithoutAliasingBytes() {
        for (deposit in listOf(true, false)) {
            val effects = helper(deposit)
            val bytes = codec.encode(effects)
            val decoded = codec.decode(bytes)
            assertArrayEquals(bytes, codec.encode(decoded))
            bytes.fill(0)
            decoded.recoveryOutputs.first().ciphertext.fill(0)
            decoded.recoveryOutputs.first().viewTag.fill(0)
            assertEffects(effects, decoded)
        }
    }

    @Test fun malformedNewRecordsCannotDecodeAsLegacy() {
        val transfer = helper(deposit = false)
        val encoded = codec.encode(transfer)
        val recoverySize = transfer.recoveryOutputs.sumOf { Bytes32.SIZE + 2 + it.ciphertext.size + it.viewTag.size }
        val recoveryOffset = encoded.size - recoverySize
        val outputOffset = recoveryOffset - 2 * Bytes32.SIZE
        val inputOffset = outputOffset - 2 * Bytes32.SIZE
        val lengthOffset = recoveryOffset + Bytes32.SIZE
        val half = recoverySize / 2

        val malformed = mapOf(
            "magic" to encoded.changed(0, 0),
            "version" to encoded.changed(4, 2),
            "note format" to encoded.changed(5, 2),
            "shape" to encoded.changed(6, 0),
            "different shape" to encoded.changed(6, 1),
            "text length" to encoded.changed(7, 0xff),
            "text encoding" to encoded.changed(9, 0xff),
            "zero digest" to encoded.copyOf().apply { fill(0, inputOffset - Bytes32.SIZE, inputOffset) },
            "duplicate nullifiers" to encoded.copyOf().apply {
                encoded.copyInto(this, inputOffset, inputOffset + Bytes32.SIZE, outputOffset)
            },
            "duplicate outputs" to encoded.copyOf().apply {
                encoded.copyInto(this, outputOffset + Bytes32.SIZE, outputOffset, outputOffset + Bytes32.SIZE)
                encoded.copyInto(this, recoveryOffset + half, recoveryOffset, recoveryOffset + Bytes32.SIZE)
            },
            "misordered recovery" to encoded.copyOf().apply {
                encoded.copyInto(this, recoveryOffset, recoveryOffset + half)
                encoded.copyInto(this, recoveryOffset + half, recoveryOffset, recoveryOffset + half)
            },
            "wrong envelope" to encoded.changed(lengthOffset + 2, 0),
            "wrong envelope kind" to encoded.changed(lengthOffset + 2 + 18, V2EnvelopeKind.DEPOSIT_NOTE.wireValue),
            "oversized frame prefix" to encoded.changed(lengthOffset, 0xff),
            "wrong frame length" to encoded.changed(lengthOffset + 1, 0),
            "missing recovery" to encoded.copyOf(recoveryOffset),
            "truncated view tag" to encoded.copyOf(encoded.size - 1),
            "trailing bytes" to (encoded + 0.toByte()),
            "oversized record" to encoded.copyOf(ClairveilHelperEffectsCodec.MAX_ENCODED_SIZE + 1)
        )
        for ((name, bytes) in malformed) {
            assertThrows(name, IllegalArgumentException::class.java) { codec.decode(bytes) }
        }
    }

    @Test fun textFieldsHaveStrictUtf8ByteBounds() {
        val large = helper(deposit = false, scope = scope.copy(chainId = "é".repeat(256)), asset = AssetId("界".repeat(128)))
        assertEffects(large, codec.decode(codec.encode(large)))

        val boundExceeded = helper(deposit = true, scope = scope.copy(chainId = "é".repeat(257)))
        val malformedUtf16 = helper(deposit = true, scope = scope.copy(shieldedAddress = "\uD800"))
        assertThrows(IllegalArgumentException::class.java) { codec.encode(boundExceeded) }
        assertThrows(IllegalArgumentException::class.java) { codec.encode(malformedUtf16) }
    }

    @Test fun onlyCompleteRecoveryCanBeWrittenAndItsShapeMustMatchTheHelperAction() {
        val deposit = helper(deposit = true)
        val transfer = helper(deposit = false)
        val legacy = ClairveilHelperEffects(scope, transfer.asset, transfer.inputs, transfer.outputs)
        codec.requireAction(deposit, ClairveilTransactionAction.CREATE_ZERO_NOTE)
        codec.requireAction(transfer, ClairveilTransactionAction.MERGE_NOTES)
        codec.requireAction(legacy, ClairveilTransactionAction.PREPARE_WITHDRAW)
        assertThrows(IllegalArgumentException::class.java) { codec.encode(legacy) }
        assertThrows(IllegalArgumentException::class.java) { codec.requireAction(deposit, ClairveilTransactionAction.DEPOSIT) }
        assertThrows(IllegalArgumentException::class.java) { codec.requireAction(transfer, ClairveilTransactionAction.CREATE_ZERO_NOTE) }
        assertThrows(IllegalArgumentException::class.java) { codec.requireAction(deposit, ClairveilTransactionAction.MERGE_NOTES) }
    }

    private fun helper(deposit: Boolean, scope: PrivacyNoteScope = this.scope, asset: AssetId = AssetId("test-asset")): ClairveilHelperEffects {
        val outputs = if (deposit) listOf(id(4)) else listOf(id(4), id(3))
        val kind = if (deposit) V2EnvelopeKind.DEPOSIT_NOTE else V2EnvelopeKind.TRANSFER_NOTE
        val recovery = outputs.mapIndexed { index, commitment ->
            val frame = V2EncryptedEnvelope.wrap(kind, ByteArray(kind.ciphertextSize) { (it + index).toByte() }).toByteArray()
            ClairveilHelperOutput(commitment, frame, if (deposit) byteArrayOf() else byteArrayOf(index.toByte(), 7))
        }
        return ClairveilHelperEffects(scope, asset, if (deposit) emptyList() else listOf(id(2), id(1)), outputs, recovery)
    }

    private fun assertEffects(expected: ClairveilHelperEffects, actual: ClairveilHelperEffects) {
        assertEquals(expected.scope, actual.scope)
        assertEquals(expected.asset, actual.asset)
        assertEquals(expected.inputs, actual.inputs)
        assertEquals(expected.outputs, actual.outputs)
        assertEquals(expected.outputs, actual.recoveryOutputs.map { it.commitment })
        for ((original, restored) in expected.recoveryOutputs.zip(actual.recoveryOutputs)) {
            assertArrayEquals(original.ciphertext, restored.ciphertext)
            assertArrayEquals(original.viewTag, restored.viewTag)
        }
    }

    private fun id(value: Int): Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE) { value.toByte() })
    private fun ByteArray.changed(index: Int, value: Int): ByteArray = copyOf().apply { this[index] = value.toByte() }
}
