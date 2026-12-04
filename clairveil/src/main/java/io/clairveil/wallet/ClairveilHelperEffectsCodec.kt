package io.clairveil.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.types.Bytes32
import io.clairveil.storage.PrivacyNoteScope
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.charset.CharacterCodingException

/**
 * Storage format for private helper reconciliation metadata, not proof, signing material, or authorization.
 * Hosts must encrypt and authenticate these bytes at rest, binding them to the same journal intent as the
 * operation and its expected transaction hash. Decoding does not verify a receipt or match a wallet scope.
 */
public object ClairveilHelperEffectsCodec {
    /** Bound for a stored byte record, before any outer transport encoding. */
    public const val MAX_ENCODED_SIZE: Int = 4096

    private const val MAGIC = 0x43564845 // CVHE
    private const val VERSION = 1
    private const val AUDIT_V2 = 1
    private const val DEPOSIT_SHAPE = 1
    private const val TRANSFER_SHAPE = 2
    private const val MAX_SCOPE_TEXT_BYTES = 512
    private const val MAX_ASSET_TEXT_BYTES = 384

    /**
     * Encodes complete V2 recovery data in proof order. Scope fields are limited to 512 UTF-8 bytes each.
     * Identifier-only legacy records cannot be encoded.
     */
    public fun encode(effects: ClairveilHelperEffects): ByteArray {
        val scope = effects.scope
        require(scope.format == ClairveilNoteFormat.AUDIT_V2 && scope.networkDigest != null) { "An explicit V2 scope is required" }
        require(effects.recoveryOutputs.size == effects.shape.outputs) { "Complete helper recovery data is required" }

        // Big-endian header, four length-prefixed UTF-8 fields, digest, proof IDs and ordered recovery frames.
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeInt(MAGIC)
            writeByte(VERSION)
            writeByte(AUDIT_V2)
            writeByte(
                when (effects.shape) {
                    HelperEffectsShape.DEPOSIT -> DEPOSIT_SHAPE
                    HelperEffectsShape.TRANSFER -> TRANSFER_SHAPE
                }
            )
            writeText(scope.chainId, MAX_SCOPE_TEXT_BYTES)
            writeText(scope.pool, MAX_SCOPE_TEXT_BYTES)
            writeText(scope.shieldedAddress, MAX_SCOPE_TEXT_BYTES)
            writeText(effects.asset.value, MAX_ASSET_TEXT_BYTES)
            write(scope.networkDigest.toByteArray())
            effects.inputs.forEach { write(it.toByteArray()) }
            effects.outputs.forEach { write(it.toByteArray()) }
            for (output in effects.recoveryOutputs) {
                write(output.commitment.toByteArray())
                val frame = output.ciphertext
                writeShort(frame.size)
                write(frame)
                write(output.viewTag)
            }
        }
        return bytes.toByteArray().also { check(it.size <= MAX_ENCODED_SIZE) }
    }

    /** Rejects unknown versions and malformed records, without falling back to identifier-only discovery. */
    public fun decode(encoded: ByteArray): ClairveilHelperEffects {
        require(encoded.size <= MAX_ENCODED_SIZE) { "Helper effects record exceeds size limit" }
        val input = DataInputStream(ByteArrayInputStream(encoded))
        return try {
            require(input.readInt() == MAGIC) { "Invalid helper effects record" }
            require(input.readUnsignedByte() == VERSION) { "Unsupported helper effects record version" }
            require(input.readUnsignedByte() == AUDIT_V2) { "Unsupported helper note format" }
            val shape = when (input.readUnsignedByte()) {
                DEPOSIT_SHAPE -> HelperEffectsShape.DEPOSIT
                TRANSFER_SHAPE -> HelperEffectsShape.TRANSFER
                else -> throw IllegalArgumentException("Unknown helper effect shape")
            }
            val chainId = input.readText(MAX_SCOPE_TEXT_BYTES)
            val pool = input.readText(MAX_SCOPE_TEXT_BYTES)
            val address = input.readText(MAX_SCOPE_TEXT_BYTES)
            val asset = AssetId(input.readText(MAX_ASSET_TEXT_BYTES))
            val scope = PrivacyNoteScope(chainId, pool, address, ClairveilNoteFormat.AUDIT_V2, input.readId())
            val inputs = List(shape.inputs) { input.readId() }
            val outputs = List(shape.outputs) { input.readId() }
            val recovery = outputs.map { expected ->
                val commitment = input.readId()
                require(commitment == expected) { "Helper recovery outputs differ from the signed output order" }
                ClairveilHelperOutput(commitment, input.readBytes(input.readUnsignedShort()), input.readBytes(shape.tagSize))
            }
            require(input.read() == -1) { "Trailing bytes in helper effects record" }
            ClairveilHelperEffects(scope, asset, inputs, outputs, recovery)
        } catch (_: EOFException) {
            throw IllegalArgumentException("Truncated helper effects record")
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Invalid helper effects text encoding")
        } catch (_: ClairveilException) {
            throw IllegalArgumentException("Invalid helper effects fields")
        }
    }

    /** Checks the journal's action against the proof shape; merge and withdrawal preparation share a shape. */
    public fun requireAction(effects: ClairveilHelperEffects, action: ClairveilTransactionAction) {
        val expected = when (action) {
            ClairveilTransactionAction.CREATE_ZERO_NOTE -> HelperEffectsShape.DEPOSIT
            ClairveilTransactionAction.MERGE_NOTES, ClairveilTransactionAction.PREPARE_WITHDRAW -> HelperEffectsShape.TRANSFER
            else -> throw IllegalArgumentException("Not a helper action")
        }
        require(effects.shape == expected) { "Helper effects do not match the journal action" }
    }

    private fun DataOutputStream.writeText(value: String, limit: Int) {
        require(value.length in 1..limit) { "Invalid helper effects text length" }
        val encoded = try { V2Encoding.utf8(value) } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Invalid helper effects text encoding")
        }
        require(encoded.size <= limit) { "Invalid helper effects text length" }
        writeShort(encoded.size)
        write(encoded)
    }

    private fun DataInputStream.readText(limit: Int): String {
        val size = readUnsignedShort()
        require(size in 1..limit) { "Invalid helper effects text length" }
        return V2Encoding.utf8(readBytes(size))
    }

    private fun DataInputStream.readId(): Bytes32 = Bytes32.from(readBytes(Bytes32.SIZE))

    private fun DataInputStream.readBytes(size: Int): ByteArray {
        // Backed by a bounded ByteArrayInputStream, so available() is the exact remaining length.
        if (size > available()) throw EOFException()
        return ByteArray(size).also { readFully(it) }
    }
}
