package io.clairveil.prover.v2

import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.CanonicalBn254Proof

/** Canonical proof and echoed metadata only, not a verified or broadcast-ready transaction. */
public class UnverifiedAuditProof(
    public val circuit: AuditFieldCircuit,
    public val artifactHash: Bytes32,
    publicInputs: List<Bytes32>,
    proof: ByteArray
) {
    private val inputs = publicInputs.toList()
    private val encoded = proof.copyOf()
    public val publicInputs: List<Bytes32> get() = inputs.toList()
    public val proof: ByteArray get() = encoded.copyOf()
    init {
        require(inputs.size == 23 && artifactHash != Bytes32.from(ByteArray(32)))
        inputs.forEach { V2Encoding.field(it.toByteArray()) }
        CanonicalBn254Proof.validate(encoded)
    }
    internal fun requireBinding(request: AuditFieldProofRequest) {
        require(circuit == request.publicInputs.circuit && artifactHash == request.artifactHash && inputs == request.publicInputs.fields) { "Audit prover response binding mismatch" }
    }
}
