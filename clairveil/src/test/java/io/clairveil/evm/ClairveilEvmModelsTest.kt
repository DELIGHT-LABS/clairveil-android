package io.clairveil.evm

import org.junit.Assert.assertThrows
import org.junit.Test

class ClairveilEvmModelsTest {
    @Test
    fun configRejectsMismatchedDepositProofCapability() {
        assertThrows(IllegalArgumentException::class.java) {
            ClairveilEvmConfig(
                rpcUrl = "https://rpc.example",
                restEndpoint = "https://rest.example",
                chainId = "test-chain",
                accountPrefix = "test",
                requireDepositProof = true,
                depositProofAbiEnabled = true,
                shieldedAddressPrefix = "clairs",
                denom = "utest",
                displayExponent = 6,
                precompileCapabilities = ClairveilEvmPrecompileCapabilities(
                    depositProofAbiEnabled = false
                )
            )
        }
    }
}
