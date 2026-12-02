package io.clairveil.sample.maroo

import io.clairveil.evm.abi.EvmPrivacyEvent
import io.clairveil.evm.abi.EvmPrivacyReceipt
import io.clairveil.evm.abi.RecoverableEvmV2AbiAdapter
import io.clairveil.evm.abi.inspectReceipt
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal val EvmPrivacyReceipt.journalStatus: String get() = when (status) {
    EvmPrivacyReceipt.Status.CONFIRMED -> "confirmed"
    EvmPrivacyReceipt.Status.REVERTED -> "failed_on_chain"
    EvmPrivacyReceipt.Status.INCLUDED_UNVERIFIED -> "included_unverified"
}

internal fun EvmPrivacyEvent.toJournalEntry(): JSONObject =
    JSONObject().put("topics", JSONArray(topics)).put("data", data)

internal fun RecoverableEvmV2AbiAdapter.classifyReceipt(hash: String, payer: String, saved: JSONObject?, receipt: JSONObject): EvmPrivacyReceipt {
    val expected = saved?.let {
        try {
            val topics = it.getJSONArray("topics")
            EvmPrivacyEvent(List(topics.length()) { i -> topics.getString(i) }, it.getString("data"))
        } catch (_: JSONException) { null } catch (_: IllegalArgumentException) { null }
    }
    return requireNotNull(inspectReceipt(hash, payer, expected, receipt))
}
