package io.clairveil.wallet

/** Metadata for the host's durable intent journal; contains no payments, notes, witness or signing authority. */
public class ClairveilTransactionRecord internal constructor(
    public val operationId: String,
    public val payloadHash: String,
    public val action: ClairveilTransactionAction,
    public val expiresAtUnix: Long,
    /** Whether the prepared final withdrawal permits export; not evidence of an actual handoff. */
    public val canRelay: Boolean
)
