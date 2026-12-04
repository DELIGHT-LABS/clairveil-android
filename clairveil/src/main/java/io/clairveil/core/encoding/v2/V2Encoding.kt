package io.clairveil.core.encoding.v2

import io.clairveil.core.account.ShieldedPublicKey
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteCommitments
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

internal object V2Encoding {
    val modulus: BigInteger get() = GoClairveilCompat.fieldModulus
    fun field(value: BigInteger, nonzero: Boolean = false): ByteArray {
        require(value.signum() >= 0 && value < modulus && (!nonzero || value.signum() != 0)) { "Noncanonical field element" }
        val bytes = value.toByteArray()
        val unsigned = if (bytes.size > 32) bytes.copyOfRange(1, bytes.size) else bytes
        return ByteArray(32).also { unsigned.copyInto(it, 32 - unsigned.size) }
    }
    fun field(bytes: ByteArray, nonzero: Boolean = false): BigInteger {
        require(bytes.size == 32) { "Field must be exactly 32 bytes" }
        return BigInteger(1, bytes).also { field(it, nonzero) }
    }
    fun point(x: BigInteger, y: BigInteger): ShieldedPublicKey {
        field(x)
        field(y)
        val decoded = GoClairveilCompat.decodePoint(GoClairveilCompat.encodePoint(EdwardsPoint(x, y)))
        require(decoded.x == x && decoded.y == y) { "Noncanonical curve point" }
        return ShieldedPublicKey(x, y, Bytes32.from(GoClairveilCompat.encodePoint(decoded)))
    }
    fun point(key: ShieldedPublicKey): ShieldedPublicKey =
        point(key.x, key.y).also { require(it.compressed == key.compressed) { "Point encoding mismatch" } }
    fun tag(domain: String): ByteArray = CryptoPrimitives.sha256(domain.encodeToByteArray()).copyOf(16)
    fun utf8(value: String): ByteArray {
        val encoded = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(value))
        return ByteArray(encoded.remaining()).also { encoded.get(it) }
    }
    fun utf8(value: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(value)).toString()
    fun noteNullifier(note: ClairveilNote, commitment: Bytes32 = NoteCommitments.noteCommitment(note)): Bytes32 = Bytes32.from(
        GoClairveilCompat.canonicalBytes(
            GoClairveilCompat.mimcHash(
                GoClairveilCompat.domainFieldV1("clairveil.note-nullifier.v1"),
                BigInteger(1, commitment.toByteArray()),
                note.randomness,
                note.receiverSpendPubKeyX,
                note.receiverSpendPubKeyY
            )
        )
    )
}
