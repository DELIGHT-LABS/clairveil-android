package io.clairveil.core.disclosure.v2

import io.clairveil.core.account.ShieldedPublicKey
import io.clairveil.core.amount.Amount128
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.types.Bytes32
import java.math.BigInteger
import java.nio.ByteBuffer

public object V2DisclosureCodec {
    public const val PLAINTEXT_SIZE: Int = 400
    private val domain = V2Encoding.tag("clairveil.disclosure-plaintext.v2")
    public fun encode(payload: V2DisclosurePlaintext): ByteArray = ByteBuffer.allocate(PLAINTEXT_SIZE).apply {
        put(domain)
        putShort(2)
        put(payload.plane.wireValue.toByte())
        put(0)
        putInt(payload.outputIndex.toInt())
        putInt(payload.policy.toInt())
        putInt(payload.bitmap.toInt())
        put(payload.commitment.toByteArray())
        put(payload.amount.toBytes16())
        put(payload.assetId.toByteArray())
        for (key in listOf(payload.senderSpend, payload.senderView, payload.recipientSpend, payload.recipientView)) {
            put(V2Encoding.field(key?.x ?: BigInteger.ZERO))
            put(V2Encoding.field(key?.y ?: BigInteger.ZERO))
        }
        put(payload.blinding.toByteArray())
    }.array()

    public fun decode(bytes: ByteArray): V2DisclosurePlaintext {
        require(bytes.size == PLAINTEXT_SIZE) { "V2 disclosure must be exactly 400 bytes" }
        val buffer = ByteBuffer.wrap(bytes)
        fun read(size: Int): ByteArray = ByteArray(size).also { buffer.get(it) }
        require(read(16).contentEquals(domain) && buffer.short.toInt() == 2) { "Invalid V2 disclosure domain/version" }
        val planeValue = buffer.get().toInt()
        val plane = V2DisclosurePlane.entries.singleOrNull { it.wireValue == planeValue }
            ?: throw IllegalArgumentException("Invalid V2 disclosure plane")
        require(buffer.get().toInt() == 0) { "Nonzero disclosure reserved byte" }
        val index = buffer.int.toLong() and 0xffff_ffffL
        val policy = buffer.int.toLong() and 0xffff_ffffL
        val bitmap = buffer.int.toLong() and 0xffff_ffffL
        val commitment = Bytes32.from(read(32))
        val amount = Amount128.fromBytes16(read(16))
        val asset = Bytes32.from(read(32))
        fun key(): ShieldedPublicKey? {
            val x = V2Encoding.field(read(32))
            val y = V2Encoding.field(read(32))
            return if (x.signum() == 0 && y.signum() == 0) null else V2Encoding.point(x, y)
        }
        val fromSpend = key()
        val fromView = key()
        val toSpend = key()
        val toView = key()
        return V2DisclosurePlaintext(
            plane, index, policy, commitment, amount, asset,
            fromSpend, fromView, toSpend, toView, Bytes32.from(read(32))
        ).also {
            require(it.bitmap == bitmap) { "Disclosure bitmap mismatch" }
        }
    }

    public fun digest(payload: V2DisclosurePlaintext, kind: AuditKind = AuditKind.TRANSFER): Bytes32 {
        require(kind == AuditKind.TRANSFER || kind == AuditKind.BATCH_TRANSFER)
        if (kind == AuditKind.BATCH_TRANSFER) {
            require(payload.outputIndex in 0..31)
            val digest = if (payload.plane == V2DisclosurePlane.USER) {
                BatchDisclosureHash.userDisclosureDigest(
                    payload.outputIndex.toInt(), V2Encoding.field(payload.commitment.toByteArray()), TransferDisclosurePolicy.fromWireValue(payload.policy.toInt()),
                    payload.amount.value, payload.senderSpend?.x ?: BigInteger.ZERO, payload.senderSpend?.y ?: BigInteger.ZERO,
                    payload.senderView?.x ?: BigInteger.ZERO, payload.senderView?.y ?: BigInteger.ZERO,
                    payload.recipientSpend?.x ?: BigInteger.ZERO, payload.recipientSpend?.y ?: BigInteger.ZERO,
                    payload.recipientView?.x ?: BigInteger.ZERO, payload.recipientView?.y ?: BigInteger.ZERO,
                    V2Encoding.field(payload.assetId.toByteArray()), V2Encoding.field(payload.blinding.toByteArray())
                )
            } else {
                BatchDisclosureHash.fullDisclosureDigest(
                    payload.outputIndex.toInt(), V2Encoding.field(payload.commitment.toByteArray()), payload.amount.value, V2Encoding.field(payload.assetId.toByteArray()),
                    requireNotNull(payload.senderSpend).x, requireNotNull(payload.senderSpend).y,
                    requireNotNull(payload.senderView).x, requireNotNull(payload.senderView).y,
                    requireNotNull(payload.recipientSpend).x, requireNotNull(payload.recipientSpend).y,
                    requireNotNull(payload.recipientView).x, requireNotNull(payload.recipientView).y, V2Encoding.field(payload.blinding.toByteArray())
                )
            }
            return Bytes32.from(V2Encoding.field(digest))
        }
        val values = listOf(
            GoClairveilCompat.hashString(if (payload.plane == V2DisclosurePlane.USER) "CLAIRVEIL_USER_DISCLOSURE_V2" else "CLAIRVEIL_FULL_DISCLOSURE_V2"),
            BigInteger.valueOf(if (payload.plane == V2DisclosurePlane.USER) payload.policy else 255L),
            BigInteger.valueOf(payload.outputIndex), BigInteger(1, payload.commitment.toByteArray()),
            payload.amount.value, BigInteger(1, payload.assetId.toByteArray()),
            payload.senderSpend?.x ?: BigInteger.ZERO, payload.senderSpend?.y ?: BigInteger.ZERO,
            payload.senderView?.x ?: BigInteger.ZERO, payload.senderView?.y ?: BigInteger.ZERO,
            payload.recipientSpend?.x ?: BigInteger.ZERO, payload.recipientSpend?.y ?: BigInteger.ZERO,
            payload.recipientView?.x ?: BigInteger.ZERO, payload.recipientView?.y ?: BigInteger.ZERO,
            BigInteger(1, payload.blinding.toByteArray())
        )
        return Bytes32.from(GoClairveilCompat.canonicalBytes(GoClairveilCompat.mimcHash(*values.toTypedArray())))
    }
}
