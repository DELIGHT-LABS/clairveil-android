package io.clairveil.wallet

import io.clairveil.prover.v2.AuditFieldProver
import io.clairveil.prover.v2.AuditVerifierArtifacts

/** One trusted prover and independently pinned VK artifacts. The bundled verifier is mandatory here. */
public class ClairveilProving(
    public val prover: AuditFieldProver,
    public val artifacts: AuditVerifierArtifacts,
    public val cryptography: ClairveilCryptography
)
