package io.clairveil.cosmos.transaction

import io.clairveil.prover.v2.VerifiedAuditProof

public sealed class CosmosClairveilMsg {
    public abstract val typeUrl: String

    /** Built only through CosmosV2MessageBuilder from a locally verified, immutable proof. */
    public class AuditV2 internal constructor(
        public val creator: String,
        public val amount: String?,
        public val recipient: String?,
        public val verified: VerifiedAuditProof
    ) : CosmosClairveilMsg() {
        override val typeUrl: String = "/clairveil.privacy.v2.Msg" + when (verified.intent.kind) {
            io.clairveil.core.audit.v2.AuditKind.DEPOSIT -> "Deposit"
            io.clairveil.core.audit.v2.AuditKind.WITHDRAW -> "Withdraw"
            io.clairveil.core.audit.v2.AuditKind.TRANSFER -> "Transfer"
            io.clairveil.core.audit.v2.AuditKind.BATCH_TRANSFER -> "BatchTransfer"
        }
    }
}
