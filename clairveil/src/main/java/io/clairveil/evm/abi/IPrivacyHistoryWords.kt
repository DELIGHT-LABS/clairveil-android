package io.clairveil.evm.abi

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.types.Bytes32

internal class IPrivacyHistoryWords(private val bytes: ByteArray) {
    fun read(kind: AuditKind): IPrivacyHistoryHints {
        val tuple = target(0, 0, 32)
        require(tuple == 32)
        return when (kind) {
            AuditKind.DEPOSIT -> IPrivacyHistoryHints(kind, emptySet(), setOf(identifier(target(tuple, 0, 128), 0, 320)))
            AuditKind.WITHDRAW -> IPrivacyHistoryHints(kind, setOf(identifier(tuple, 2, 224)), emptySet())
            AuditKind.TRANSFER, AuditKind.BATCH_TRANSFER -> {
                val ins = target(tuple, 2, 192)
                val outs = target(tuple, 3, 192)
                val n = word(ins)
                val m = word(outs)
                kind.validateCounts(n, m)
                fun identifiers(base: Int, count: Int, output: Boolean): Set<Bytes32> = buildSet {
                    for (i in 0 until count) {
                        val head = base + 32
                        val id = if (output) identifier(target(head, i, count * 32), 0, 320) else identifier(head, i, count * 32)
                        require(add(id))
                    }
                }
                IPrivacyHistoryHints(kind, identifiers(ins, n, false), identifiers(outs, m, true))
            }
        }
    }

    private fun word(pos: Int): Int {
        require(pos >= 0 && pos <= bytes.size - 32 && pos % 32 == 0)
        // Offsets, counts and lengths are bounded by the one-MiB calldata limit.
        require((pos until pos + 29).all { bytes[it] == 0.toByte() })
        return ((bytes[pos + 29].toInt() and 255) shl 16) or ((bytes[pos + 30].toInt() and 255) shl 8) or (bytes[pos + 31].toInt() and 255)
    }

    private fun target(base: Int, field: Int, headSize: Int): Int {
        val distance = word(base + 32 * field)
        require(distance in headSize..(bytes.size - 32 - base) && distance % 32 == 0)
        return base + distance
    }

    private fun identifier(base: Int, field: Int, headSize: Int): Bytes32 {
        val offset = target(base, field, headSize)
        require(word(offset) == 32 && offset <= bytes.size - 64)
        return Bytes32.from(bytes.copyOfRange(offset + 32, offset + 64))
    }
}
