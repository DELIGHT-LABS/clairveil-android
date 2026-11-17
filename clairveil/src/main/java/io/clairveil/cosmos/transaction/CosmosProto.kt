package io.clairveil.cosmos.transaction

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/** Minimal wire encoder shared by the existing and explicit V2 Cosmos message paths. */
internal object CosmosProto {
    fun message(vararg fields: ByteArray?): ByteArray = message(fields.asList())

    fun message(fields: List<ByteArray?>): ByteArray = ByteArrayOutputStream().apply {
        fields.filterNotNull().forEach { write(it, 0, it.size) }
    }.toByteArray()

    fun string(fieldNumber: Int, value: String): ByteArray? =
        if (value.isEmpty()) null else bytes(fieldNumber, value.encodeToByteArray())

    fun bytes(fieldNumber: Int, value: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        writeVarint(((fieldNumber shl 3) or 2).toLong())
        writeVarint(value.size.toLong())
        write(value, 0, value.size)
    }.toByteArray()

    fun bytesOrNull(fieldNumber: Int, value: ByteArray): ByteArray? =
        if (value.isEmpty()) null else bytes(fieldNumber, value)

    fun uint32(fieldNumber: Int, value: Int): ByteArray? =
        if (value == 0) null else uint64(fieldNumber, value.toLong())

    fun uint64(fieldNumber: Int, value: Long): ByteArray? =
        if (value == 0L) {
            null
        } else {
            ByteArrayOutputStream().apply {
                writeVarint((fieldNumber shl 3).toLong())
                writeVarint(value)
            }.toByteArray()
        }

    fun uint64(fieldNumber: Int, value: BigInteger): ByteArray? {
        require(value.signum() >= 0 && value.bitLength() <= 64)
        return uint64(fieldNumber, value.toLong())
    }

    fun int64(fieldNumber: Int, value: Long): ByteArray? = uint64(fieldNumber, value)

    private fun ByteArrayOutputStream.writeVarint(value: Long) {
        var current = value
        while (true) {
            if ((current and 0x7f.inv().toLong()) == 0L) {
                write(current.toInt())
                return
            }
            write(((current and 0x7f) or 0x80).toInt())
            current = current ushr 7
        }
    }
}
