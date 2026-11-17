package io.clairveil.wallet

import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.transaction.TxResult
import io.clairveil.prover.v2.VerifiedAuditProof
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Public proof and private approval metadata. One-shot; never a restart-safe authorization. */
public class ClairveilPreparedTransaction internal constructor(
    public val action: ClairveilTransactionAction,
    public val operationId: String,
    public val payloadHash: String,
    public val proof: VerifiedAuditProof,
    public val details: ClairveilTransactionDetails,
    private val send: suspend () -> TxResult,
    private val cancel: suspend () -> Unit,
    private val relay: (suspend () -> VerifiedAuditProof)? = null
) {
    private var consumed = false
    private var scoped = false
    public val canRelay: Boolean get() = relay != null
    public val expiresAtUnix: Long get() = proof.intent.expiresAtUnix

    /** After this helper confirms, refresh and prepare again for a separate approval. */
    public val requiresAnotherStep: Boolean get() = when (action) {
        ClairveilTransactionAction.CREATE_ZERO_NOTE, ClairveilTransactionAction.MERGE_NOTES, ClairveilTransactionAction.PREPARE_WITHDRAW -> true
        ClairveilTransactionAction.DEPOSIT, ClairveilTransactionAction.TRANSFER, ClairveilTransactionAction.BATCH_TRANSFER, ClairveilTransactionAction.WITHDRAW -> false
    }

    /** The verified public disclosure choice for the corresponding details.payments entry. */
    public fun outputDisclosure(index: Int): TransferDisclosureOptions = proof.intent.outputs[index].let {
        TransferDisclosureOptions(TransferDisclosurePolicy.fromWireValue(it.userPrivacyPolicy), it.userDisclosureMode, it.userDisclosureTargetPubKey.copyOf())
    }
    public fun hasSelfViewDisclosure(index: Int): Boolean = proof.intent.outputs[index].selfViewDisclosurePayload.isNotEmpty()

    /** Run an approval flow. Leaving without submitting or handing off discards the preparation, even on cancellation. */
    public suspend fun <T> use(block: suspend (ClairveilPreparedTransaction) -> T): T {
        synchronized(this) {
            check(!consumed && !scoped) { "Prepared transaction is no longer available for an approval scope" }
            scoped = true
        }
        var primary: Throwable? = null
        try {
            return block(this)
        } catch (error: Throwable) {
            primary = error
            throw error
        } finally {
            if (tryConsume()) {
                try { withContext(NonCancellable) { cancel() } } catch (cleanup: Throwable) {
                    if (primary == null) throw cleanup
                    primary.addSuppressed(cleanup)
                }
            }
        }
    }

    public suspend fun submit(): TxResult { consume(); return send() }
    public suspend fun discard() { consume(); withContext(NonCancellable) { cancel() } }
    public suspend fun handoff(): VerifiedAuditProof {
        check(relay != null) { "Only the final withdrawal may be relayed" }
        consume()
        return relay.invoke()
    }

    private fun consume() { check(tryConsume()) { "Transaction was already submitted, discarded or handed off" } }

    @Synchronized
    private fun tryConsume(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }
}
