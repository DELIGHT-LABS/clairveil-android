package io.clairveil.sample.data

import io.clairveil.core.encoding.Hex
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.wallet.ClairveilHelperEffects
import io.clairveil.wallet.ClairveilHelperEffectsCodec
import io.clairveil.wallet.ClairveilTransactionAction
import io.clairveil.wallet.ClairveilTransactionRecord
import org.json.JSONObject

internal class SampleJournal(private val db: SampleDatabase, private val namespace: String, private val evm: Boolean = false) {
    suspend fun open(record: ClairveilTransactionRecord, owner: String): PrivacySubmissionObserver {
        db.update(namespace) { state ->
            check(!state.has(record.operationId))
            state.put(record.operationId, JSONObject().put("id", record.operationId).put("owner", owner).put("payer", if (record.canRelay) "pending" else owner).put("action", record.action.name).put("relay_allowed", record.canRelay).put("status", "proof_ready").put("payload_hash", record.payloadHash).put("expires", record.expiresAtUnix).put("created", System.currentTimeMillis()).put("hash", "").put("height", 0).put("error", ""))
        }
        return observer(record.operationId)
    }
    suspend fun recordHelperEffects(id: String, effects: ClairveilHelperEffects) = edit(id) { row ->
        check(row.getString("status") == "proof_ready" && row.getString("hash").isEmpty() && !row.has("helper_effects")) {
            "Helper evidence must be journaled once before signing"
        }
        val action = requireNotNull(ClairveilTransactionAction.entries.firstOrNull { it.name == row.opt("action") })
        ClairveilHelperEffectsCodec.requireAction(effects, action)
        // SampleDatabase encrypts this field; history omits both old object records and new codec bytes.
        row.put("helper_effects", Hex.encode(ClairveilHelperEffectsCodec.encode(effects)))
    }
    fun observer(id: String): PrivacySubmissionObserver = object : PrivacySubmissionObserver {
        override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) {
            val digest = if (evm) "0x" + Hex.encode(SampleCrypto.keccak256(signedTransaction)) else Hex.encode(SampleCrypto.sha256(signedTransaction))
            check(digest.equals(expectedTxHash, true))
            edit(id) { row ->
                check(row.optString("hash").isEmpty()) { "This operation already has a broadcast attempt" }
                row.put("hash", expectedTxHash).put("tx_bytes_hash", Hex.encode(SampleCrypto.sha256(signedTransaction))).put("status", "broadcasting")
            }
        }
        override suspend fun accepted(txHash: String) { edit(id) { row -> check(row.getString("hash").equals(txHash, true)); row.put("status", "submitted") } }
    }
    suspend fun status(id: String, status: String, height: Long = 0, error: String = "") = edit(id) { it.put("status", status).put("height", height).put("error", error.take(512)) }
    suspend fun failed(id: String, error: String) = edit(id) {
        if (it.optString("status") !in setOf("confirmed", "failed_on_chain", "discarded")) {
            it.put("status", if (it.optString("hash").isNotBlank() || it.optString("status").startsWith("relay_")) "unknown" else "not_broadcast").put("error", error.take(512))
        }
    }
    suspend fun list(): List<JSONObject> = db.read(namespace) { state ->
        state.keys().asSequence()
            .map { JSONObject(state.getJSONObject(it).toString()).apply { remove("helper_effects") } }
            .sortedByDescending { it.getLong("created") }
            .toList()
    }
    suspend fun edit(id: String, change: (JSONObject) -> Unit) { db.update(namespace) { state -> change(state.getJSONObject(id)) } }
}
