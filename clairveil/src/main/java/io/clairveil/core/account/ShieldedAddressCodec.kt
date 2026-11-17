package io.clairveil.core.account

import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.protocol.ClairveilProtocol
import io.clairveil.core.types.Bytes32

public object ShieldedAddressCodec {
    private const val GO_PAYLOAD_SIZE = Bytes32.SIZE * 2

    internal fun encode(
        prefix: String,
        spendPublicKey: EdwardsPoint,
        viewPublicKey: EdwardsPoint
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
            viewPublicKey = viewPublicKey.toPublicKey(viewCompressed)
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
        throw IllegalArgumentException("Shielded addresses require two canonical compressed public keys")
    }

    private fun EdwardsPoint.toPublicKey(compressed: ByteArray): ShieldedPublicKey =
        ShieldedPublicKey(
            x = x,
            y = y,
            compressed = Bytes32.from(compressed)
        )
}
