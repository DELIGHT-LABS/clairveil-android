package io.clairveil.core.planning

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire

/** Indices in ascending amount order. Null means a user-paid zero-note step is needed. */
internal data class JoinSplitInputs(val first: Int, val second: Int, val final: Boolean) {
    companion object {
        fun select(amounts: List<BaseUnits>, target: BaseUnits): JoinSplitInputs? {
            Amount128.fromBaseUnits(target)
            clairveilRequire(amounts.isNotEmpty() && amounts.fold(BaseUnits.ZERO, BaseUnits::plus) >= target, ClairveilErrorCode.INVALID_AMOUNT) {
                "Insufficient spendable balance"
            }
            val single = amounts.indexOfFirst { it >= target }
            if (amounts.first().isZero()) {
                if (single > 0) return JoinSplitInputs(single, 0, true)
                if (single == 0 && amounts.size > 1) return if (amounts[1].isZero()) JoinSplitInputs(0, 1, true) else JoinSplitInputs(1, 0, true)
            }

            // The sorted two-pointer walk finds the smallest sufficient sum and the largest legal merge
            // without constructing all pairs. Stable indices break ties between equal-value notes.
            val firstIndex = HashMap<BaseUnits, Int>()
            amounts.forEachIndexed { i, value -> if (value !in firstIndex) firstIndex[value] = i }
            var low = amounts.indexOfFirst { !it.isZero() }
            var high = amounts.lastIndex
            var best: JoinSplitInputs? = null
            var bestTotal: BaseUnits? = null
            var merge: JoinSplitInputs? = null
            var mergeTotal = BaseUnits.ZERO
            while (low >= 0 && low < high) {
                val a = amounts[low]
                val b = amounts[high]
                val total = a + b
                val i = firstIndex.getValue(a)
                val j = if (a == b) i + 1 else firstIndex.getValue(b)
                when {
                    total.value > Amount128.MAX_VALUE -> high--
                    total >= target -> {
                        if (bestTotal == null || total < bestTotal || total == bestTotal && b < amounts[requireNotNull(best).second]) {
                            best = JoinSplitInputs(i, j, true)
                            bestTotal = total
                        }
                        high--
                    }
                    else -> {
                        if (total > mergeTotal) { merge = JoinSplitInputs(i, j, false); mergeTotal = total }
                        low++
                    }
                }
            }
            if (best != null || single >= 0) return best
            return requireNotNull(merge) { "No input pair fits the uint128 proof limit" }
        }
    }
}
