package io.clairveil.prover.v2

import java.io.File

/** Host-owned, immutable app-private files for one circuit. No witness or wallet data belongs here. */
public data class AuditProvingFiles(public val r1cs: File, public val provingKey: File)
