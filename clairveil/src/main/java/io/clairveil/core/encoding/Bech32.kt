package io.clairveil.core.encoding

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

public object Bech32 {
    private const val charset = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val generator = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    public fun encode(hrp: String, data: ByteArray): String {
        clairveilRequire(hrp.isNotBlank(), ClairveilErrorCode.INVALID_ADDRESS) {
            "Bech32 prefix must not be blank"
        }
        val normalizedHrp = hrp.lowercase()
        clairveilRequire(hrp == normalizedHrp, ClairveilErrorCode.INVALID_ADDRESS) {
            "Bech32 prefix must be lowercase"
        }
        val fiveBitData = convertBits(data, 8, 5, pad = true)
        val checksum = createChecksum(normalizedHrp, fiveBitData)
        return buildString {
            append(normalizedHrp)
            append('1')
            for (value in fiveBitData + checksum) {
                append(charset[value.toInt()])
            }
        }
    }

    public fun decode(value: String): Pair<String, ByteArray> {
        clairveilRequire(value == value.lowercase() || value == value.uppercase(), ClairveilErrorCode.INVALID_ADDRESS) {
            "Bech32 string must not mix cases"
        }
        val normalized = value.lowercase()
        val separator = normalized.lastIndexOf('1')
        clairveilRequire(separator in 1 until normalized.length - 6, ClairveilErrorCode.INVALID_ADDRESS) {
            "Invalid Bech32 separator"
        }
        val hrp = normalized.substring(0, separator)
        val raw = normalized.substring(separator + 1)
        val data = ByteArray(raw.length)
        raw.forEachIndexed { index, char ->
            val decoded = charset.indexOf(char)
            clairveilRequire(decoded >= 0, ClairveilErrorCode.INVALID_ADDRESS) {
                "Invalid Bech32 character at offset $index"
            }
            data[index] = decoded.toByte()
        }
        clairveilRequire(verifyChecksum(hrp, data), ClairveilErrorCode.INVALID_ADDRESS) {
            "Invalid Bech32 checksum"
        }
        return hrp to convertBits(data.copyOf(data.size - 6), 5, 8, pad = false)
    }

    private fun createChecksum(hrp: String, data: ByteArray): ByteArray {
        val values = hrpExpand(hrp) + data + ByteArray(6)
        val polymod = polymod(values) xor 1
        val checksum = ByteArray(6)
        for (i in 0 until 6) {
            checksum[i] = ((polymod shr 5 * (5 - i)) and 31).toByte()
        }
        return checksum
    }

    private fun verifyChecksum(hrp: String, data: ByteArray): Boolean = polymod(hrpExpand(hrp) + data) == 1

    private fun hrpExpand(hrp: String): ByteArray {
        val out = ByteArray(hrp.length * 2 + 1)
        for (i in hrp.indices) {
            out[i] = (hrp[i].code shr 5).toByte()
        }
        out[hrp.length] = 0
        for (i in hrp.indices) {
            out[hrp.length + 1 + i] = (hrp[i].code and 31).toByte()
        }
        return out
    }

    private fun polymod(values: ByteArray): Int {
        var chk = 1
        for (raw in values) {
            val top = chk ushr 25
            chk = (chk and 0x1ffffff) shl 5 xor (raw.toInt() and 0xff)
            for (i in 0 until 5) {
                if (((top ushr i) and 1) == 1) {
                    chk = chk xor generator[i]
                }
            }
        }
        return chk
    }

    private fun convertBits(data: ByteArray, fromBits: Int, toBits: Int, pad: Boolean): ByteArray {
        var acc = 0
        var bits = 0
        val maxv = (1 shl toBits) - 1
        val out = mutableListOf<Byte>()
        for (raw in data) {
            val value = raw.toInt() and 0xff
            clairveilRequire(value ushr fromBits == 0, ClairveilErrorCode.INVALID_ADDRESS) {
                "Invalid Bech32 data range"
            }
            acc = (acc shl fromBits) or value
            bits += fromBits
            while (bits >= toBits) {
                bits -= toBits
                out.add(((acc ushr bits) and maxv).toByte())
            }
        }
        if (pad) {
            if (bits > 0) {
                out.add(((acc shl (toBits - bits)) and maxv).toByte())
            }
        } else {
            clairveilRequire(bits < fromBits, ClairveilErrorCode.INVALID_ADDRESS) {
                "Invalid Bech32 padding"
            }
            clairveilRequire(((acc shl (toBits - bits)) and maxv) == 0, ClairveilErrorCode.INVALID_ADDRESS) {
                "Non-zero Bech32 padding"
            }
        }
        return out.toByteArray()
    }
}
