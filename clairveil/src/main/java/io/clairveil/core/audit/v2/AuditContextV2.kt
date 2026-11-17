package io.clairveil.core.audit.v2

import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.nio.ByteBuffer

/** Canonical PI0..20 only. It does not authenticate a node, audit registry or proof. */
public class AuditContextV2(public val kind: AuditKind, publicInputs: List<Bytes32>) {
    private val fields = publicInputs.toList()
    public val publicInputs: List<Bytes32> get() = fields.toList()
    public val key: AuditKeyV2
    public val inputCount: Int
    public val outputCount: Int
    init {
        require(fields.size == 21) { "Audit context requires exactly 21 public fields" }
        val numbers = fields.map { V2Encoding.field(it.toByteArray()) }
        for (i in listOf(0, 1, 2, 3, 15, 17, 18, 19, 20)) require(numbers[i].bitLength() <= 128) { "Audit uint128 field overflow" }
        for (i in listOf(4, 7)) require(numbers[i].signum() > 0 && numbers[i].bitLength() <= 64) { "Invalid audit epoch or expiry" }
        require(numbers[9].bitLength() <= 5 && numbers[10].bitLength() <= 6) { "Invalid audit counts" }
        inputCount = numbers[9].toInt()
        outputCount = numbers[10].toInt()
        kind.validateCounts(inputCount, outputCount)
        key = AuditKeyV2.fromPoint64(fields[5].toByteArray() + fields[6].toByteArray())
        val id = key.keyId.toByteArray()
        require(numbers[2] == BigInteger(1, id.copyOf(16)) && numbers[3] == BigInteger(1, id.copyOfRange(16, 32))) { "Audit PI key identity mismatch" }
    }
    internal fun transcript(nonce: ByteArray): List<BigInteger> {
        require(nonce.size == 16)
        return listOf(BigInteger.valueOf(2), BigInteger.valueOf(2), BigInteger.valueOf(kind.wireValue.toLong())) +
            fields.map { V2Encoding.field(it.toByteArray()) } + BigInteger(1, nonce)
    }
    public fun contextHash(nonce: ByteArray): Bytes32 = Bytes32.from(
        CryptoPrimitives.sha256(
            "clairveil.audit.context.v2".encodeToByteArray(),
            transcript(nonce).flatMap { V2Encoding.field(it).toList() }.toByteArray()
        )
    )
    public companion object {
        public const val CIRCUIT_SET_ID: String = "privacy-note-v1-u128-audit-field-v1"
        public fun networkDigest(chainId: String, genesisNonce: Bytes32): Bytes32 {
            require(chainId.isNotEmpty() && chainId.all { it.code in 0x20..0x7e }) { "Chain ID must be printable ASCII" }
            fun lp(bytes: ByteArray): ByteArray = ByteBuffer.allocate(4 + bytes.size).putInt(bytes.size).put(bytes).array()
            return Bytes32.from(
                CryptoPrimitives.sha256(
                    "clairveil.audit.network.v1".encodeToByteArray(),
                    lp(chainId.encodeToByteArray()),
                    genesisNonce.toByteArray(),
                    lp(CIRCUIT_SET_ID.encodeToByteArray())
                )
            )
        }
        public fun publicTargetDigest(kind: AuditKind, addressBytes: ByteArray): Bytes32 {
            require(kind == AuditKind.DEPOSIT || kind == AuditKind.WITHDRAW)
            require(addressBytes.isNotEmpty())
            return Bytes32.from(
                CryptoPrimitives.sha256(
                    "clairveil.audit.public-target.v1".encodeToByteArray(),
                    byteArrayOf(kind.wireValue.toByte()),
                    ByteBuffer.allocate(4).putInt(addressBytes.size).array(),
                    addressBytes
                )
            )
        }
    }
}
