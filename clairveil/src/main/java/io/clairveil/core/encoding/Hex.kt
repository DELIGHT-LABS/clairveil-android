package io.clairveil.core.encoding

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilError
import io.clairveil.core.error.clairveilRequire

public object Hex {
    private val alphabet = "0123456789abcdef".toCharArray()

    public fun encode(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        var j = 0
        for (byte in bytes) {
            val v = byte.toInt() and 0xff
            out[j++] = alphabet[v ushr 4]
            out[j++] = alphabet[v and 0x0f]
        }
        return String(out)
    }

    public fun decode(value: String): ByteArray {
        val normalized = value.removePrefix("0x").removePrefix("0X")
        clairveilRequire(normalized.length % 2 == 0, ClairveilErrorCode.INVALID_HEX) {
            "Hex value must have an even number of characters"
        }
        val out = ByteArray(normalized.length / 2)
        var i = 0
        while (i < normalized.length) {
            val hi = normalized[i].digitToIntOrNull(16)
                ?: clairveilError(ClairveilErrorCode.INVALID_HEX, "Invalid hex character at offset $i")
            val lo = normalized[i + 1].digitToIntOrNull(16)
                ?: clairveilError(ClairveilErrorCode.INVALID_HEX, "Invalid hex character at offset ${i + 1}")
            out[i / 2] = ((hi shl 4) or lo).toByte()
            i += 2
        }
        return out
    }
}
