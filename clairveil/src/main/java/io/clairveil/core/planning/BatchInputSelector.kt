package io.clairveil.core.planning

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.note.SpendableNote
import java.math.BigInteger

/** Prefer a small input count. A full output vector cannot accommodate change. */
internal object BatchInputSelector {
    fun select(notes: List<SpendableNote>, target: BaseUnits, allowChange: Boolean): List<SpendableNote> {
        val max = if (allowChange) Amount128.MAX_VALUE else target.value
        val sorted = notes.filter { it.note.amount.value <= max }.sortedByDescending { it.note.amount.value }
        sorted.firstOrNull { it.note.amount == target }?.let { return listOf(it) }
        val chosen = mutableListOf<SpendableNote>()
        var sum = BigInteger.ZERO
        for (note in sorted) {
            if (chosen.size == 16) break
            val next = sum + note.note.amount.value
            if (next <= max) {
                chosen += note
                sum = next
                if (sum >= target.value) return chosen
            }
        }

        // Greedy can miss an exact subset (e.g. 9, 6, 4 for 10). Bound CPU and stack on mobile.
        chosen.clear()
        var budget = 50000
        fun search(start: Int, total: BigInteger): Boolean {
            val slots = 16 - chosen.size
            if (start == sorted.size || slots == 0 || total + sorted[start].note.amount.value * slots.toBigInteger() < target.value) return false
            var previous: BigInteger? = null
            for (i in start until sorted.size) {
                if (--budget < 0) return false
                val amount = sorted[i].note.amount.value
                val next = total + amount
                if (amount == previous || next > max) continue
                previous = amount
                chosen += sorted[i]
                if (next >= target.value || search(i + 1, next)) return true
                chosen.removeAt(chosen.lastIndex)
            }
            return false
        }
        require(search(0, BigInteger.ZERO)) {
            if (allowChange) {
                "No fundable batch selection within uint128 and 16 inputs; consolidate notes or reduce payments"
            } else {
                "No exact batch selection found; leave an output slot for change or prepare exact notes"
            }
        }
        return chosen
    }
}
