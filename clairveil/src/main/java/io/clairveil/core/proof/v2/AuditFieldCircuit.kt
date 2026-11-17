package io.clairveil.core.proof.v2

import io.clairveil.core.audit.v2.AuditKind

/** Pinned v0.6.1 circuit identities; HTTP route and JSON envelope versions are independent. */
public enum class AuditFieldCircuit(public val kind: AuditKind, public val circuitId: String, public val secretFieldCount: Int) {
    DEPOSIT(AuditKind.DEPOSIT, "deposit-audit-field-u128-v1", 8),
    WITHDRAW(AuditKind.WITHDRAW, "spend-audit-field-u128-v1", 75),
    TRANSFER(AuditKind.TRANSFER, "joinsplit-2x2-audit-field-u128-v1", 167),
    BATCH_TRANSFER(AuditKind.BATCH_TRANSFER, "batch-joinsplit-16x32-audit-field-u128-v1", 1418);

    public val publicInputSchemaSha256: String get() = when (this) {
        DEPOSIT -> "80b74ba0aa18f13e9379bf18df7a7828f1d0ae997da8339dc47dc88a5306ca9c"
        WITHDRAW -> "6e7576dea2a86f54d8606f0c88d64b5b814b5f4c36c0889dcc54af4a63546ce7"
        TRANSFER -> "1a2108c9101745f83aca90d0aca2f90cca143243c58364732c879329883518b7"
        BATCH_TRANSFER -> "e405f7e1c0bbed8168a93d9853ec6da3cb7acd5c35bb593e597a2839cebfd724"
    }

    public companion object {
        public fun forKind(kind: AuditKind): AuditFieldCircuit = entries.single { it.kind == kind }
    }
}
