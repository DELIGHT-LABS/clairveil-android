package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditProofPreparation
import io.clairveil.core.proof.v2.AuditPublicInputs
import io.clairveil.core.types.Bytes32

/** Single short-lived trusted-prover export; never a wallet persistence or DApp DTO. */
public class AuditFieldProofRequest private constructor(
    public val publicInputs: AuditPublicInputs,
    public val artifactHash: Bytes32,
    private val witness: GnarkAuditWitness
) : AutoCloseable {
    internal fun exportWitness(): ByteArray = witness.exportBytes()
    override fun close() { witness.close() }
    override fun toString(): String = "AuditFieldProofRequest(<redacted>)"
    public companion object {
        /** Takes ownership of the witness, including on validation failure. */
        public fun create(prepared: AuditProofPreparation, witness: GnarkAuditWitness): AuditFieldProofRequest = try {
            prepared.requireOpen(); witness.validateFor(prepared)
            AuditFieldProofRequest(prepared.publicInputs, prepared.snapshot.artifactHash, witness)
        } catch (error: Throwable) { witness.close(); throw error }
    }
}
