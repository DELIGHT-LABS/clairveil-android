package io.clairveil.core

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class Amount128Test {
    private fun fixture(): JSONObject = JSONObject(
        requireNotNull(javaClass.getResourceAsStream("/conformance/privacy_amount128_go_v0_6_1.json"))
            .bufferedReader().use { it.readText() }
    )

    @Test
    fun encodingsMatchTaggedGoImplementationExactly() {
        val json = fixture()
        assertEquals("v0.6.1", json.getJSONObject("provenance").getString("tag"))
        assertEquals("fad307abddd0daa1c880f2e423668f5c58a0e578", json.getJSONObject("provenance").getString("commit"))
        assertEquals("3c8b3e14422ab356e3183d75a2ea3383095f7fe7769eb12f6684c51755ca5449", json.getJSONObject("provenance").getString("source_sha256"))
        val vectors = json.getJSONArray("vectors")
        for (index in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(index)
            val decimal = vector.getString("decimal")
            val amount = Amount128.parse(decimal)
            assertEquals(decimal, amount.toString())
            assertEquals(vector.getString("bytes16_hex"), Hex.encode(amount.toBytes16()))
            assertEquals(vector.getString("bytes32_hex"), Hex.encode(amount.toBytes32()))
            assertEquals(amount, Amount128.fromBytes16(Hex.decode(vector.getString("bytes16_hex"))))
            assertEquals(amount, Amount128.fromBytes32(Hex.decode(vector.getString("bytes32_hex"))))
            assertEquals(amount, Amount128.fromBaseUnits(amount.toBaseUnits()))
        }
    }

    @Test
    fun checkedArithmeticMatchesAllGoPairs() {
        val vectors = fixture().getJSONArray("arithmetic")
        for (index in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(index)
            val left = Amount128.parse(vector.getString("left"))
            val right = Amount128.parse(vector.getString("right"))
            assertEquals(vector.getInt("comparison"), left.compareTo(right))
            if (vector.isNull("sum")) {
                assertThrows(ClairveilException::class.java) { left + right }
            } else {
                assertEquals(vector.getString("sum"), (left + right).toString())
            }
            if (vector.isNull("difference")) {
                assertThrows(ClairveilException::class.java) { left - right }
            } else {
                assertEquals(vector.getString("difference"), (left - right).toString())
            }
        }
    }

    @Test
    fun nonCanonicalDecimalsAreRejectedAsInGo() {
        val values = fixture().getJSONArray("invalid_decimals")
        for (index in 0 until values.length()) {
            val error = assertThrows(ClairveilException::class.java) { Amount128.parse(values.getString(index)) }
            assertEquals(ClairveilErrorCode.INVALID_AMOUNT, error.code)
        }
    }

    @Test
    fun fieldsRejectEveryNonzeroUpperByteAndWrongLengths() {
        val values = fixture().getJSONArray("invalid_fields32_hex")
        for (index in 0 until values.length()) {
            assertThrows(ClairveilException::class.java) { Amount128.fromBytes32(Hex.decode(values.getString(index))) }
        }
        for (size in listOf(0, 15, 17, 31, 33)) {
            assertThrows(ClairveilException::class.java) { Amount128.fromBytes16(ByteArray(size)) }
        }
        for (size in listOf(0, 16, 31, 33)) {
            assertThrows(ClairveilException::class.java) { Amount128.fromBytes32(ByteArray(size)) }
        }
    }

    @Test
    fun encodingNeverTruncatesAndDoesNotExposeMutableStorage() {
        assertThrows(ClairveilException::class.java) { Amount128.fromBigInteger(BigInteger.valueOf(-1)) }
        assertThrows(ClairveilException::class.java) { Amount128.fromBigInteger(Amount128.MAX_VALUE + BigInteger.ONE) }
        val encoded = ByteArray(16) { 0xff.toByte() }
        val amount = Amount128.fromBytes16(encoded)
        encoded.fill(0)
        amount.toBytes16().fill(0)
        assertArrayEquals(ByteArray(16) { 0xff.toByte() }, amount.toBytes16())
        assertEquals(Amount128.MAX_VALUE, amount.value)
    }

    @Test
    fun perProofTotalsAreBoundedButAccountingRemainsUnbounded() {
        val max = BaseUnits(Amount128.MAX_VALUE)
        assertEquals(Amount128.MAX_VALUE, Amount128.sum(listOf(max - BaseUnits.of(1), BaseUnits.of(1))).value)
        assertThrows(ClairveilException::class.java) { Amount128.sum(listOf(max, BaseUnits.of(1))) }
        assertEquals(BaseUnits(Amount128.MAX_VALUE * BigInteger.TWO), max + max)
        assertEquals(Amount128.ZERO, Amount128.sum(emptyList()))
    }
}
