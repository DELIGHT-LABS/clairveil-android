package io.clairveil.wallet

import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.prover.v2.VerifiedAuditProof
import io.clairveil.storage.PrivacyNoteScope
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

    @Volatile internal var confirmedHelperReceipt: TxResult? = null
        private set
    private var scoped = false
    private var awaitingHelperReturn = false
    public val canRelay: Boolean get() = relay != null
    public val expiresAtUnix: Long get() = proof.intent.expiresAtUnix

    /** After this helper confirms, use prepareAfterHelper for the next, separately approved step. */
    public val requiresAnotherStep: Boolean get() = when (action) {
        ClairveilTransactionAction.CREATE_ZERO_NOTE, ClairveilTransactionAction.MERGE_NOTES, ClairveilTransactionAction.PREPARE_WITHDRAW -> true
        ClairveilTransactionAction.DEPOSIT, ClairveilTransactionAction.TRANSFER, ClairveilTransactionAction.BATCH_TRANSFER, ClairveilTransactionAction.WITHDRAW -> false
    }

    /** All helper outputs belong to this wallet, including a zero-valued change output. */
    public val helperEffects: ClairveilHelperEffects? get() {
        if (!requiresAnotherStep) return null
        val trust = proof.snapshot.runtime.trust
        val owner = details.payments.map { it.address.encoded }.distinct().single()
        return ClairveilHelperEffects(
            PrivacyNoteScope.auditV2(trust.chainId, "privacy", owner, trust.networkNonce),
            details.asset,
            proof.intent.nullifiers,
            proof.intent.outputs.map { it.commitment },
            proof.intent.outputs.map { ClairveilHelperOutput(it.commitment, it.ciphertext, it.viewTag) }
        )
    }

    /** Commitments addressed to the given shielded account, including change. Use with the authenticated intent. */
    public fun ownedOutputCommitments(shieldedAddress: String): Set<Bytes32> {
        require(shieldedAddress.isNotBlank())
        val payments = details.payments
        val outputs = proof.intent.outputs
        check(payments.size == outputs.size) { "Payments differ from the verified intent" }
        return buildSet {
            for (index in payments.indices) if (payments[index].address.encoded == shieldedAddress) {
                add(outputs[index].commitment)
            }
        }
    }

    /** The verified public disclosure choice for the corresponding details.payments entry. */
    public fun outputDisclosure(index: Int): TransferDisclosureOptions = proof.intent.outputs[index].let {
        TransferDisclosureOptions(TransferDisclosurePolicy.fromWireValue(it.userPrivacyPolicy), it.userDisclosureMode, it.userDisclosureTargetPubKey.copyOf())
    }
    public fun hasSelfViewDisclosure(index: Int): Boolean = proof.intent.outputs[index].selfViewDisclosurePayload.isNotEmpty()

    /** Run an approval flow. Leaving without submitting or handing off discards the preparation, even on cancellation. */
    public suspend fun <T> use(block: suspend (ClairveilPreparedTransaction) -> T): T {
        synchronized(this) {
            check(!consumed && !scoped && !awaitingHelperReturn) { "Prepared transaction is not available for an approval scope" }
            scoped = true
        }
        var primary: Throwable? = null
        try {
            return block(this)
        } catch (error: Throwable) {
            primary = error
            throw error
        } finally {
            try { discardIfUnsubmitted() } catch (cleanup: Throwable) {
                if (primary == null) throw cleanup
                primary.addSuppressed(cleanup)
            }
        }
    }

    public suspend fun submit(): TxResult {
        consume(forApproval = true)
        return send().also { if (requiresAnotherStep) confirmedHelperReceipt = TxResult(it.txHash, it.heightOrBlock) }
    }
    public suspend fun discard() { consume(); withContext(NonCancellable) { cancel() } }
    public suspend fun handoff(): VerifiedAuditProof {
        check(relay != null) { "Only the final withdrawal may be relayed" }
        consume(forApproval = true)
        return relay.invoke()
    }

    @Synchronized
    internal fun holdForHelperReturn() {
        check(!consumed && !scoped && !awaitingHelperReturn)
        awaitingHelperReturn = true
    }

    @Synchronized
    internal fun releaseForHelperApproval() {
        check(!consumed && awaitingHelperReturn) { "The helper continuation did not return a live preparation" }
        awaitingHelperReturn = false
    }

    internal suspend fun discardIfUnsubmitted() {
        if (tryConsume()) withContext(NonCancellable) { cancel() }
    }

    @Synchronized
    private fun consume(forApproval: Boolean = false) {
        check(!forApproval || !awaitingHelperReturn) { "Return the helper continuation before approval" }
        check(tryConsume()) { "Transaction was already submitted, discarded or handed off" }
    }

    @Synchronized
    private fun tryConsume(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }
}
