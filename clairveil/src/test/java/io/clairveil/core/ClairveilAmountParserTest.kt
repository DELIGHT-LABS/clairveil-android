package io.clairveil.core

import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.amount.ClairveilAmountParser
import io.clairveil.core.error.ClairveilException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ClairveilAmountParserTest {
    @Test
    fun displayParsingPreserves128BitsWithoutCappingAccounting() {
        assertEquals(
            BaseUnits(Amount128.MAX_VALUE),
            ClairveilAmountParser.parseAmount("340282366920938463463.374607431768211455", "utest", 18)
        )
        val walletTotal = BaseUnits(Amount128.MAX_VALUE * java.math.BigInteger.TWO)
        assertEquals(walletTotal, ClairveilAmountParser.parseAmount("${walletTotal}utest", "utest", 18))
    }

    @Test
    fun displayAndBaseUnitInputsDoNotDependOnAChainConfig() {
        assertEquals(BaseUnits.of(1_250_000), ClairveilAmountParser.parseAmount("1.25", "utest", 6))
        assertEquals(BaseUnits.of(7), ClairveilAmountParser.parseAmount("7utest", "utest", 18))
        assertEquals(BaseUnits.ZERO, ClairveilAmountParser.parseAmount("0", "utest", 0))
        assertEquals(BaseUnits.of(1), ClairveilAmountParser.parseAmount("0.000000000000000001", "utest", 18))
    }

    @Test
    fun invalidPrecisionAndAmountsAreNeverRounded() {
        for (amount in listOf("0.0000001", "-1", "invalid", "1.2uother", "1e999999999", "0".repeat(2050))) {
            assertThrows(ClairveilException::class.java) { ClairveilAmountParser.parseAmount(amount, "utest", 6) }
        }
        assertThrows(IllegalArgumentException::class.java) { ClairveilAmountParser.parseAmount("1", "", 6) }
        assertThrows(IllegalArgumentException::class.java) { ClairveilAmountParser.parseAmount("1", "utest", -1) }
        assertThrows(IllegalArgumentException::class.java) { ClairveilAmountParser.parseAmount("1", "utest", 256) }
    }
}
