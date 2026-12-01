package io.clairveil.sample.wallet

import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.reservation.isActiveReservationStatus
import io.clairveil.sample.maroo.MarooLocalWallet
import io.clairveil.sample.maroo.classifyReceipt
import io.clairveil.sample.maroo.releaseRevertedInputs
import io.clairveil.storage.NoteSpendState
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

internal suspend fun SampleSession.reconcileMarooHistory(
    maroo: MarooLocalWallet,
    history: List<JSONObject>,
    balance: PrivacyBalanceSnapshot
): Boolean {
    val byOperation = reservations.listReservations().groupBy { it.operationId }
    val unspent = balance.notes.filter { it.state == NoteSpendState.VERIFIED_UNSPENT }
        .mapNotNull { it.nullifier?.let { nf -> "nullifier:" + nf.toHex() } }.toSet()
    val pending = history.filter { row ->
        if (row.optString("owner") != account.id || row.optString("hash").isBlank()) return@filter false
        when (row.getString("status")) {
            "submitted", "broadcasting", "unknown" -> true
            "failed_on_chain" -> byOperation[row.getString("id")].orEmpty().any { isActiveReservationStatus(it.status) }
            "included_unverified" -> row.has("expected_maroo_event")
            // Earlier releases also used confirmed for a status-only lookup.
            "confirmed" -> !row.has("expected_maroo_event")
            else -> false
        }
    }
    if (pending.isEmpty()) return false
    var released = false
    val chain = queryReceiptOrNull { maroo.rpc.getChainId() }
    if (chain != maroo.abi.deployment.evmChainId) return false
    for (row in pending) {
        val id = row.getString("id")
        val hash = row.getString("hash")
        val payer = accounts.singleOrNull { it.id == row.optString("payer") } ?: continue
        val expected = row.optJSONObject("expected_maroo_event")
        val outcome = queryReceiptOrNull {
            maroo.rpc.minedReceipt(hash)?.let { maroo.abi.classifyReceipt(hash, payer.address, expected, it) }
        } ?: continue
        if (releaseRevertedInputs(reservations, byOperation[id].orEmpty(), outcome, balance.stateHeight, unspent)) released = true
        val message = when {
            outcome.status != "included_unverified" -> ""
            expected == null -> "No expected privacy event was saved for this older transaction."
            else -> "Receipt found. The expected Maroo privacy event could not be verified."
        }
        if (row.optString("status") != outcome.status || row.optLong("height") != outcome.height || row.optString("error") != message) {
            journal.status(id, outcome.status, outcome.height, message)
        }
    }
    return released
}

private suspend fun <T> queryReceiptOrNull(query: suspend () -> T): T? =
    try { query() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
