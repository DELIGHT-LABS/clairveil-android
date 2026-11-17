package io.clairveil.core.audit.v2

import io.clairveil.core.encoding.v2.V2Encoding
import java.math.BigInteger

/** Exact fixed-rate Suite 2 SAFE schedule. BigInteger arithmetic is not constant-time. */
internal class AuditSponge(tagIndex: Int, private val schedule: List<Int>) : AutoCloseable {
    private val p = V2Encoding.modulus
    private val state = arrayOf(BigInteger.ZERO, AuditFieldConstants.tags[tagIndex * 2], AuditFieldConstants.tags[tagIndex * 2 + 1])
    private var absorbed = 0
    private var squeezed = 0
    private val calls = mutableListOf<Int>()
    fun absorb(values: List<BigInteger>) {
        for (value in values) {
            if (absorbed == 1) {
                permute()
                absorbed = 0
            }
            state[absorbed] = (state[absorbed] + value).mod(p)
            absorbed++
        }
        calls += Int.MIN_VALUE or values.size
        squeezed = 1
    }
    fun squeeze(): BigInteger {
        if (squeezed == 1) {
            permute()
            squeezed = 0
            absorbed = 0
        }
        val value = state[squeezed++]
        calls += 1
        return value
    }
    fun finish() { check(calls == schedule) { "Audit SAFE schedule mismatch" } }
    private fun external() {
        val sum = state.fold(BigInteger.ZERO, BigInteger::add)
        for (i in 0..2) state[i] = (state[i] + sum).mod(p)
    }
    private fun sbox(value: BigInteger): BigInteger {
        val square = value.multiply(value).mod(p)
        return square.multiply(square).mod(p).multiply(value).mod(p)
    }
    private fun permute() {
        external()
        var constant = 0
        repeat(64) { round ->
            val full = round < 4 || round >= 60
            repeat(if (full) 3 else 1) { i -> state[i] = (state[i] + AuditFieldConstants.roundConstants[constant++]).mod(p) }
            if (full) {
                for (i in 0..2) state[i] = sbox(state[i])
                external()
            } else {
                state[0] = sbox(state[0])
                val sum = state.fold(BigInteger.ZERO, BigInteger::add)
                state[0] = (state[0] + sum).mod(p)
                state[1] = (state[1] + sum).mod(p)
                state[2] = (state[2].shiftLeft(1) + sum).mod(p)
            }
        }
    }
    override fun close() {
        state.fill(BigInteger.ZERO)
        calls.clear()
    }
    companion object {
        fun hash2(tag: Int, values: List<BigInteger>): List<BigInteger> =
            AuditSponge(tag, listOf(Int.MIN_VALUE or values.size, 1, 1)).use {
                it.absorb(values)
                val result = listOf(it.squeeze(), it.squeeze())
                it.finish()
                result
            }
    }
}
