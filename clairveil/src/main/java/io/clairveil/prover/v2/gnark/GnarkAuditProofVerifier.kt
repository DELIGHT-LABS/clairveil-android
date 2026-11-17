package io.clairveil.prover.v2.gnark

import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.prover.v2.AuditProofVerifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Actual BN254 Groth16 verification using Clairveil v0.6.1's gnark/gnark-crypto versions.
 * Only public data crosses JNI. The proof session authenticates the selected circuit/VK pins.
 */
public class GnarkAuditProofVerifier : AuditProofVerifier {
    override suspend fun verify(
        circuit: AuditFieldCircuit,
        verifyingKey: ByteArray,
        publicWitness: ByteArray,
        proof: ByteArray
    ): Boolean {
        currentCoroutineContext().ensureActive()
        if (verifyingKey.size != 1068 || publicWitness.size != 748 || proof.size != 164) return false
        val key = verifyingKey.copyOf()
        val public = publicWitness.copyOf()
        val encoded = proof.copyOf()
        return workers.withPermit {
            withContext(Dispatchers.Default) {
                currentCoroutineContext().ensureActive()
                val valid = NativeAuditVerifier.verify(circuit.kind.wireValue, key, public, encoded)
                currentCoroutineContext().ensureActive()
                valid
            }
        }
    }

    private companion object {
        // Bound CPU/memory use across verifier instances without caching untrusted keys or proofs.
        val workers = Semaphore(2)
    }
}
