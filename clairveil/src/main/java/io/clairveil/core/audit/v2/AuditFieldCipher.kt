package io.clairveil.core.audit.v2

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Functionally reference-compatible JVM implementation for development/conformance only.
 * BigInteger curve/field operations are variable-time and immutable values cannot be reliably erased.
 * Production wallets must inject a reviewed native [AuditEncryptionProvider]; this is never a default.
 */
public class AuditFieldCipher private constructor() : AuditEncryptionProvider, AuditDecryptionProvider {
    override fun encrypt(context: AuditContextV2, plaintext: AuditPlaintext): AuditEncryption {
        val scalar = GoClairveilCompat.randomScalar()
        val nonce = CryptoPrimitives.randomBytes(16)
        return try { encryptDeterministic(context, plaintext, scalar, nonce) } finally { nonce.fill(0) }
    }

    internal fun encryptDeterministic(context: AuditContextV2, plaintext: AuditPlaintext, scalar: BigInteger, nonce: ByteArray): AuditEncryption {
        require(plaintext.kind == context.kind) { "Audit plaintext kind mismatch" }
        require(scalar.signum() > 0 && scalar < GoClairveilCompat.curveOrder) { "Invalid encryption scalar" }
        val ephemeral = GoClairveilCompat.derivePublicKey(scalar)
        val shared = GoClairveilCompat.scalarMultiply(EdwardsPoint(context.key.point.x, context.key.point.y), scalar)
        val transcript = context.transcript(nonce)
        val plain = plaintext.exportFields().map { V2Encoding.field(it.toByteArray()) }
        val key = kdf(shared, ephemeral, transcript)
        val aad = transcript + listOf(ephemeral.x, ephemeral.y, BigInteger.valueOf(plain.size.toLong()))
        val ciphertext = AuditSponge(context.kind.wireValue, schedule(plain.size, aad.size)).use { sponge ->
            sponge.absorb(key)
            sponge.absorb(aad)
            val cipher = plain.map { value ->
                val encrypted = (value + sponge.squeeze()).mod(V2Encoding.modulus)
                sponge.absorb(listOf(value))
                encrypted
            } + sponge.squeeze()
            sponge.finish()
            cipher
        }
        val publicPoint = V2Encoding.point(ephemeral.x, ephemeral.y)
        val frame = AuditEnvelopeV2.create(
            context,
            nonce,
            publicPoint,
            ciphertext.dropLast(1).map { Bytes32.from(V2Encoding.field(it)) },
            Bytes32.from(V2Encoding.field(ciphertext.last()))
        )
        val witness = V2Encoding.field(scalar)
        return try { AuditEncryption.fromProvider(context, frame, computeRoot(context, frame), witness) } finally { witness.fill(0) }
    }

    override fun decrypt(context: AuditContextV2, envelope: AuditEnvelopeV2, expectedRoot: AuditCipherRoot, secretKey: SecretBytes32): AuditPlaintext {
        try {
            require(envelope.kind == context.kind && envelope.inputCount == context.inputCount && envelope.outputCount == context.outputCount)
            require(computeRoot(context, envelope) == expectedRoot)
            val scalar = secretKey.useBytes { BigInteger(1, it) }
            require(scalar.signum() > 0 && scalar < GoClairveilCompat.curveOrder)
            val own = GoClairveilCompat.derivePublicKey(scalar)
            require(own.x == context.key.point.x && own.y == context.key.point.y)
            val ephemeral = EdwardsPoint(envelope.ephemeral.x, envelope.ephemeral.y)
            val shared = GoClairveilCompat.scalarMultiply(ephemeral, scalar)
            val transcript = context.transcript(envelope.nonce)
            val key = kdf(shared, ephemeral, transcript)
            val aad = transcript + listOf(ephemeral.x, ephemeral.y, BigInteger.valueOf(context.kind.plaintextFields.toLong()))
            return AuditSponge(context.kind.wireValue, schedule(context.kind.plaintextFields, aad.size)).use { sponge ->
                sponge.absorb(key)
                sponge.absorb(aad)
                val plain = envelope.ciphertext.map { cipher ->
                    val value = (V2Encoding.field(cipher.toByteArray()) - sponge.squeeze()).mod(V2Encoding.modulus)
                    sponge.absorb(listOf(value))
                    Bytes32.from(V2Encoding.field(value))
                }
                require(MessageDigest.isEqual(V2Encoding.field(sponge.squeeze()), envelope.tag.toByteArray()))
                sponge.finish()
                AuditPlaintext(context.kind, plain)
            }
        } catch (_: Exception) {
            throw ClairveilException(ClairveilErrorCode.INVALID_DISCLOSURE, "Audit decryption failed")
        }
    }

    private fun kdf(shared: EdwardsPoint, ephemeral: EdwardsPoint, transcript: List<BigInteger>): List<BigInteger> =
        AuditSponge.hash2(0, listOf(shared.x, shared.y, ephemeral.x, ephemeral.y) + transcript)
    private fun schedule(n: Int, aad: Int): List<Int> =
        listOf(Int.MIN_VALUE or 2, Int.MIN_VALUE or aad) + List(n) { listOf(1, Int.MIN_VALUE or 1) }.flatten() + 1

    public companion object {
        public fun developmentJvm(): AuditFieldCipher = AuditFieldCipher()

        /** Public root calculation is not tag authentication or proof/chain verification. */
        public fun computeRoot(context: AuditContextV2, envelope: AuditEnvelopeV2): AuditCipherRoot {
            require(envelope.kind == context.kind && envelope.inputCount == context.inputCount && envelope.outputCount == context.outputCount)
            val ephemeral = envelope.ephemeral
            val values = context.transcript(envelope.nonce) + listOf(ephemeral.x, ephemeral.y) +
                (envelope.ciphertext + envelope.tag).map { V2Encoding.field(it.toByteArray()) }
            val root = AuditSponge.hash2(4 + context.kind.wireValue, values)
            return AuditCipherRoot(Bytes32.from(V2Encoding.field(root[0])), Bytes32.from(V2Encoding.field(root[1])))
        }
    }
}
