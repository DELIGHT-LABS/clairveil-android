package io.clairveil.sample.wallet

import io.clairveil.sample.maroo.toJournalEntry
import io.clairveil.wallet.ClairveilPreparedTransaction
import io.clairveil.wallet.ClairveilTransactionAction
import io.clairveil.wallet.ClairveilWallet
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.math.BigInteger

/** Sample host policy. The SDK prepares one step; only this approved sequence can sign another. */
internal class SampleTransactionRunner(
    private val session: SampleSession,
    private val phase: (String) -> Unit,
    private val log: (String) -> Unit,
    private val approve: suspend (ClairveilPreparedTransaction, DevelopmentAccount, Int) -> Boolean,
    private val refresh: suspend () -> Unit,
    private val refreshHistory: suspend () -> Unit
) {
    suspend fun execute(draft: TransactionDraft) {
        val expiry = System.currentTimeMillis() / 1000 + draft.expirySeconds
        var confirmedHelper: ClairveilPreparedTransaction? = null
        for (number in 1..32) {
            phase("Proving step $number")
            val previous = confirmedHelper
            val step = if (previous == null) {
                prepare(session.wallet, draft, expiry)
            } else {
                session.wallet.prepareAfterHelper(previous) { prepare(this, draft, expiry) } ?: run {
                    phase("Waiting for confirmed helper evidence")
                    log("status=waiting_for_helper_evidence\nhelper_operation=${previous.operationId}\nNo follow-up was signed. Check the confirmed helper in History.")
                    refreshHistory()
                    return
                }
            }
            val continueSequence = try {
                step.use {
                    val payer = if (step.canRelay) session.accounts.single { it.id == draft.relayerId && it.id != session.account.id } else session.account
                    if (step.canRelay) session.journal.edit(step.operationId) { it.put("payer", payer.id) }
                    log("prepared=${step.action}\nstep=$number\noperation=${step.operationId}\ntx_payer=${payer.address}")
                    if (!draft.autoSign && !approve(step, payer, number)) {
                        step.discard()
                        session.journal.status(step.operationId, "discarded")
                        log("status=discarded")
                        return@use false
                    }
                    phase("Signing and broadcasting")
                    val principal = when (step.action) {
                        ClairveilTransactionAction.DEPOSIT, ClairveilTransactionAction.CREATE_ZERO_NOTE -> requireNotNull(step.details.publicAmount).value
                        else -> BigInteger.ZERO
                    }
                    val fee = session.profile.config.feeAmount.removeSuffix(session.profile.config.denom).toBigInteger()
                    require(session.maroo != null || session.bank(payer.address) >= principal + fee) { "Fee payer has insufficient transparent funds" }
                    step.helperEffects?.let { session.journal.recordHelperEffects(step.operationId, it) }
                    session.maroo?.abi?.let { abi ->
                        val event = abi.expectedEvent(step.proof, payer.address)
                        session.journal.edit(step.operationId) { it.put("expected_maroo_event", event.toJournalEntry()) }
                    }
                    val result = if (step.canRelay) {
                        session.journal.status(step.operationId, "relay_exporting")
                        val proof = step.handoff()
                        session.journal.status(step.operationId, "relay_handed_off")
                        session.relaySubmitter(payer).submit(proof, session.journal.observer(step.operationId))
                    } else {
                        step.submit()
                    }
                    session.journal.status(step.operationId, "confirmed", requireNotNull(result.heightOrBlock))
                    log("status=confirmed\naction=${step.action}\ntxhash=${result.txHash}\nheight=${result.heightOrBlock}")
                    draft.autoPlan && step.requiresAnotherStep
                }
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    runCatching { session.journal.failed(step.operationId, "Step interrupted; check the submission record") }
                        .exceptionOrNull()?.let(error::addSuppressed)
                }
                throw error
            }
            if (!continueSequence) {
                refresh()
                return
            }
            confirmedHelper = step
        }
        error("Preparation step limit reached; inspect notes before continuing")
    }

    private suspend fun prepare(wallet: ClairveilWallet, draft: TransactionDraft, expiry: Long): ClairveilPreparedTransaction {
        require(expiry > System.currentTimeMillis() / 1000) { "Approved sequence expired" }
        val asset = session.asset
        return when (draft.mode) {
            TransactionDraft.Mode.DEPOSIT -> wallet.prepareDeposit(asset, draft.amount, expiry, draft.memo)
            TransactionDraft.Mode.TRANSFER -> wallet.prepareTransferStep(draft.payments.single(), expiry, draft.disclosures.single(), draft.selfView)
            TransactionDraft.Mode.BATCH -> wallet.prepareBatchTransfer(draft.payments, expiry, draft.disclosures, draft.selfView)
            TransactionDraft.Mode.WITHDRAW, TransactionDraft.Mode.RELAY_WITHDRAW -> wallet.prepareWithdrawStep(asset, draft.amount, draft.recipient, expiry, draft.mode == TransactionDraft.Mode.RELAY_WITHDRAW, draft.selfView)
        }
    }
}
