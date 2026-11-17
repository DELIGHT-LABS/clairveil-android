package io.clairveil.query.rest

import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import org.json.JSONObject

internal object HttpV2NullifierDecoder {
    fun decode(raw: String, requested: List<Bytes32>): List<NullifierStatus> {
        require(raw.length <= 1024 * 1024)
        val json = JSONObject(raw)
        val statuses = json.optJSONArray("statuses") ?: return requested.map(NullifierStatus::unknown)
        val entries = List(statuses.length()) {
            val item = statuses.getJSONObject(it)
            val text = item.get("nullifier") as? String ?: error("Missing nullifier")
            require(text.matches(Regex("[0-9a-f]{64}")))
            Bytes32.fromHex(text) to (item.opt("used") as? Boolean)
        }.groupBy { it.first }
        require(entries.keys.all { it in requested }) { "Unrequested nullifier in response" }
        return requested.map { nullifier ->
            val entry = entries[nullifier]?.singleOrNull()
            when (entry?.second) {
                true -> NullifierStatus.spent(nullifier)
                false -> NullifierStatus.verifiedUnspent(nullifier)
                null -> NullifierStatus.unknown(nullifier)
            }
        }
    }
}
