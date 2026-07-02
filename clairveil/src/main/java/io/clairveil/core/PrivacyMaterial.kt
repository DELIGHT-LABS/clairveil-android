package io.clairveil.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger

public class RootSeed private constructor(bytes: ByteArray) {
    private val value: ByteArray = bytes.copyOf()

    public fun toByteArray(): ByteArray = value.copyOf()

    public companion object {
        public fun fromBytes(bytes: ByteArray): RootSeed {
            clairveilRequire(bytes.size >= 16, ClairveilErrorCode.INVALID_BYTES) {
                "Root seed must be at least 16 bytes"
            }
            return RootSeed(bytes)
        }

        public fun random(size: Int = 32): RootSeed {
            clairveilRequire(size >= 16, ClairveilErrorCode.INVALID_BYTES) {
                "Root seed size must be at least 16 bytes"
            }
            return RootSeed(CryptoPrimitives.randomBytes(size))
        }
    }
}

public class ShieldedAddress(
    public val prefix: String,
    public val version: Int,
    public val encryptionPublicKey: Bytes32,
    public val spendTag: ByteArray,
    public val viewTag: ByteArray,
    public val encoded: String,
    public val spendPublicKey: ShieldedPublicKey? = null,
    public val viewPublicKey: ShieldedPublicKey? = null,
    public val depositEncryptionSeed: Bytes32? = null
) {
    init {
        clairveilRequire(spendTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "Spend tag must be 16 bytes"
        }
        clairveilRequire(viewTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "View tag must be 16 bytes"
        }
    }

    override fun toString(): String = encoded

    override fun equals(other: Any?): Boolean =
        other is ShieldedAddress && encoded == other.encoded

    override fun hashCode(): Int = encoded.hashCode()
}

public data class ShieldedPublicKey(
    public val x: BigInteger,
    public val y: BigInteger,
    public val compressed: Bytes32
)

public object ShieldedAddressCodec {
    private const val PAYLOAD_SIZE = 1 + Bytes32.SIZE + 16 + 16
    private const val GO_PAYLOAD_SIZE = Bytes32.SIZE * 2

    public fun encode(
        prefix: String,
        encryptionPublicKey: Bytes32,
        spendTag: ByteArray,
        viewTag: ByteArray
    ): ShieldedAddress {
        clairveilRequire(spendTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "Spend tag must be 16 bytes"
        }
        clairveilRequire(viewTag.size == 16, ClairveilErrorCode.INVALID_ADDRESS) {
            "View tag must be 16 bytes"
        }
        val payload = ByteArrayOutputStream(PAYLOAD_SIZE).apply {
            write(ClairveilProtocol.SHIELDED_ADDRESS_VERSION)
            write(encryptionPublicKey.toByteArray())
            write(spendTag)
            write(viewTag)
        }.toByteArray()
        val encoded = Bech32.encode(prefix, payload)
        return ShieldedAddress(
            prefix = prefix,
            version = ClairveilProtocol.SHIELDED_ADDRESS_VERSION,
            encryptionPublicKey = encryptionPublicKey,
            spendTag = spendTag.copyOf(),
            viewTag = viewTag.copyOf(),
            encoded = encoded
        )
    }

    internal fun encode(
        prefix: String,
        spendPublicKey: EdwardsPoint,
        viewPublicKey: EdwardsPoint,
        depositEncryptionSeed: Bytes32?
    ): ShieldedAddress {
        val spendCompressed = GoClairveilCompat.encodePoint(spendPublicKey)
        val viewCompressed = GoClairveilCompat.encodePoint(viewPublicKey)
        val payload = spendCompressed + viewCompressed
        val encoded = Bech32.encode(prefix, payload)
        return ShieldedAddress(
            prefix = prefix,
            version = ClairveilProtocol.SHIELDED_ADDRESS_VERSION,
            encryptionPublicKey = Bytes32.from(viewCompressed),
            spendTag = spendCompressed.copyOfRange(0, 16),
            viewTag = viewCompressed.copyOfRange(0, 16),
            encoded = encoded,
            spendPublicKey = spendPublicKey.toPublicKey(spendCompressed),
            viewPublicKey = viewPublicKey.toPublicKey(viewCompressed),
            depositEncryptionSeed = depositEncryptionSeed
        )
    }

    public fun decode(encoded: String): ShieldedAddress {
        val (prefix, payload) = Bech32.decode(encoded)
        if (payload.size == GO_PAYLOAD_SIZE) {
            val spendCompressed = payload.copyOfRange(0, Bytes32.SIZE)
            val viewCompressed = payload.copyOfRange(Bytes32.SIZE, GO_PAYLOAD_SIZE)
            val spendPoint = GoClairveilCompat.decodePoint(spendCompressed)
            val viewPoint = GoClairveilCompat.decodePoint(viewCompressed)
            return ShieldedAddress(
                prefix = prefix,
                version = ClairveilProtocol.SHIELDED_ADDRESS_VERSION,
                encryptionPublicKey = Bytes32.from(viewCompressed),
                spendTag = spendCompressed.copyOfRange(0, 16),
                viewTag = viewCompressed.copyOfRange(0, 16),
                encoded = encoded.lowercase(),
                spendPublicKey = spendPoint.toPublicKey(spendCompressed),
                viewPublicKey = viewPoint.toPublicKey(viewCompressed)
            )
        }
        clairveilRequire(payload.size == PAYLOAD_SIZE, ClairveilErrorCode.INVALID_ADDRESS) {
            "Unexpected shielded address payload size"
        }
        val version = payload[0].toInt() and 0xff
        clairveilRequire(version == ClairveilProtocol.SHIELDED_ADDRESS_VERSION, ClairveilErrorCode.INVALID_ADDRESS) {
            "Unsupported shielded address version $version"
        }
        val encryptionPublicKey = Bytes32.from(payload.copyOfRange(1, 33))
        val spendTag = payload.copyOfRange(33, 49)
        val viewTag = payload.copyOfRange(49, 65)
        return ShieldedAddress(
            prefix = prefix,
            version = version,
            encryptionPublicKey = encryptionPublicKey,
            spendTag = spendTag,
            viewTag = viewTag,
            encoded = encoded.lowercase()
        )
    }

    private fun EdwardsPoint.toPublicKey(compressed: ByteArray): ShieldedPublicKey =
        ShieldedPublicKey(
            x = x,
            y = y,
            compressed = Bytes32.from(compressed)
        )
}

public data class PrivacyMaterial(
    public val rootSeed: Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE)),
    public val rootFingerprint: Bytes32,
    public val spendKey: Bytes32,
    public val viewKey: Bytes32,
    public val disclosureKey: Bytes32,
    public val disclosurePublicKey: ShieldedPublicKey? = null,
    public val encryptionPublicKey: Bytes32,
    public val shieldedAddress: ShieldedAddress,
    public val spendPublicKey: ShieldedPublicKey? = shieldedAddress.spendPublicKey,
    public val viewPublicKey: ShieldedPublicKey? = shieldedAddress.viewPublicKey
)

internal fun EdwardsPoint.toPublicKey(compressed: ByteArray): ShieldedPublicKey =
    ShieldedPublicKey(
        x = x,
        y = y,
        compressed = Bytes32.from(compressed)
    )
