package io.clairveil.evm.account

import io.clairveil.core.encoding.Hex
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class EvmAccountRecoveryTest {
    // Public test key 1. Signatures independently generated with ethers using the Go root message.
    private val address = "0x7e5f4552091a69125d5dfcb7b8c2659029395bdf"
    private val publicKey = Hex.decode("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")
    private val signature = Hex.decode("b3195117a16f4ec9e3226012ecc54093a0a5ee7274b40fe00c4b340ab28dc3e97d7326f67fafb3ea7e471c6f67d777a127d4c07b0c4095be8e997774aeeef7de01")

    private fun recover(bytes: ByteArray, eoa: String = address, pub: ByteArray = publicKey) =
        ClairveilEvmAccounts.deriveFromRecoverableRootSignature(eoa, pub, bytes, "maroo", "clairs")

    @Test fun restoresTheGoWalletForEitherEthereumParityEncoding() {
        val ethereum = signature.copyOf().also { it[64] = (it[64] + 27).toByte() }
        for (input in listOf(signature, ethereum)) {
            val original = input.copyOf()
            recover(input).use { assertEquals("3b955823a4b7a4ce4b9f1d0b64ecab9882d82d5c495780c25e85ce361ee24d15", it.rootFingerprint.toHex()) }
            assertArrayEquals(original, input)
        }
    }

    @Test
    fun preservesBothLegacySignatureLengthsWithoutSwitchingWallets() {
        for (input in listOf(signature, signature.copyOf(64))) {
            ClairveilEvmAccounts.deriveFromRootSignature(address, publicKey, input, "maroo", "clairs").use {
                assertEquals("44ff5282e27d254ad8c48339416f9c9373ce45f66ec87c1307ed88e7fbdef733", it.rootFingerprint.toHex())
            }
        }
    }

    @Test fun rejectsWrongMessageSignerAndNoncanonicalSignatures() {
        val personalSign = Hex.decode("9ba00fdf5fac92e19a4bf2e936b7ac04b9d6adb2eb892586f6ab146cc54138d20a9c891238508282948d611c7d91ead839a935678be54ec39d5e0f69db59657900")
        for (invalid in listOf(
            personalSign,
            signature.copyOf(64),
            signature.copyOf().also { it[64] = 37 },
            signature.copyOf().also { it[64] = (1 - it[64]).toByte() },
            signature.copyOf().also { it.fill(0, 0, 32) },
            signature.copyOf().also { it.fill(-1, 32, 64) }
        )) assertThrows(IllegalArgumentException::class.java) { recover(invalid).close() }
        assertThrows(IllegalArgumentException::class.java) { recover(signature, "0x" + "11".repeat(20)).close() }
        assertThrows(IllegalArgumentException::class.java) { recover(signature, pub = publicKey.copyOf().also { it[0] = 4 }).close() }
    }
}
