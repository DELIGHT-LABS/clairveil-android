package io.clairveil.evm

import io.clairveil.core.encoding.Hex
import io.clairveil.evm.signing.ClairveilEvmLegacyRawTransactionSigner
import io.clairveil.evm.signing.ClairveilEvmLegacyTransaction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger

class ClairveilEvmLegacyRawTransactionSignerTest {
    @Test
    fun signingPayloadMatchesEthersLegacyEip155Vector() {
        val tx = fixtureTransaction()

        assertEquals(
            "e60301834c4b4094100000000000000000000000000000000000000b80841234567882032f8080",
            Hex.encode(ClairveilEvmLegacyRawTransactionSigner.signingPayload(tx))
        )
        assertEquals(
            "bdb18a6a6699418def276fcd0c1731e4725d820cf884dae3bd607996a06e6178",
            Hex.encode(ClairveilEvmLegacyRawTransactionSigner.signingHash(tx))
        )
    }

    @Test
    fun encodesSignedLegacyTransactionWithEip155V() {
        val tx = fixtureTransaction()
        val signature = ByteArray(65)
        signature[31] = 1
        signature[63] = 2
        signature[64] = 1

        val raw = ClairveilEvmLegacyRawTransactionSigner.encodeSigned(tx, signature)

        assertEquals(
            "e60301834c4b4094100000000000000000000000000000000000000b8084123456788206820102",
            Hex.encode(raw)
        )
    }

    @Test
    fun signPassesSigningHashToCallback() {
        val tx = fixtureTransaction()
        var observedHash = ByteArray(0)

        ClairveilEvmLegacyRawTransactionSigner.sign(tx) { hash ->
            observedHash = hash
            ByteArray(65).also {
                it[31] = 1
                it[63] = 2
            }
        }

        assertArrayEquals(ClairveilEvmLegacyRawTransactionSigner.signingHash(tx), observedHash)
    }

    private fun fixtureTransaction(): ClairveilEvmLegacyTransaction =
        ClairveilEvmLegacyTransaction(
            chainId = 815,
            nonce = BigInteger.valueOf(3),
            gasPrice = BigInteger.ONE,
            gasLimit = BigInteger.valueOf(5_000_000),
            toAddress = "0x100000000000000000000000000000000000000b",
            valueWei = BigInteger.ZERO,
            data = Hex.decode("12345678")
        )
}
