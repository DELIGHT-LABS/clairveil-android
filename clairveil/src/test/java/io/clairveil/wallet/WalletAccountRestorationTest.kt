package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.encoding.Hex
import io.clairveil.cosmos.account.ClairveilCosmosAccounts
import io.clairveil.evm.account.ClairveilEvmAccounts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WalletAccountRestorationTest {
    private val publicKey = Hex.decode("0279be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798")

    @Test fun cosmosRestoresTheSameRootWithOrWithoutTheRecoveryByte() {
        checkRoot("e60551485e2d2f99ac65350d398c1c254423b62bf4de3998f875d67b3515d136") {
            ClairveilCosmosAccounts.deriveFromRootSignature(publicKey, it, "test", "tests", "local")
        }
    }

    @Test fun evmRestoresTheSameRootWithOrWithoutTheRecoveryByte() {
        checkRoot("7f98026220782a414576d64114ab0083ccc936347dd28011812b8d50ee4fbdc8") {
            ClairveilEvmAccounts.deriveFromRootSignature("0x" + "11".repeat(20), publicKey, it, "test", "tests")
        }
    }

    private fun checkRoot(expected: String, derive: (ByteArray) -> PrivacyMaterial) {
        val compact = ByteArray(64) { (it + 1).toByte() }
        for (signature in listOf(compact, compact + 27.toByte())) {
            val original = signature.copyOf()
            derive(signature).use { assertEquals(expected, it.rootFingerprint.toHex()) }
            assertArrayEquals(original, signature)
        }
    }
}
