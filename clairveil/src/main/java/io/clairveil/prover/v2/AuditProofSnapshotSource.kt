package io.clairveil.prover.v2

import io.clairveil.core.proof.v2.AuditProofSnapshot

/** Fresh trusted runtime plus the exact currently selected manifest; called before and after proving. */
public fun interface AuditProofSnapshotSource {
    public suspend fun load(): AuditProofSnapshot
}
