package io.clairveil.prover

internal object ProverJson {
    fun decodeHttpError(response: String, statusCode: Int): ClairveilProverHttpError {
        val json = StrictJson.parseObject(response, "prover error")
        StrictJson.requireAllowedKeys(json, setOf("version", "code", "message", "retryable"), setOf("version", "code", "message"), "prover error")
        val code = ClairveilProverHttpErrorCode.entries.single { it.wireValue == json.get("code") }
        require(statusCode in code.statuses)
        require(json.get("message") is String)
        val retryable = if (json.has("retryable")) json.get("retryable").also { require(it is Boolean) } as Boolean else false
        return ClairveilProverHttpError(json.getString("version"), code, "Prover request rejected", retryable)
    }

    fun decodeRuntimeStatus(response: String): ClairveilProverRuntimeStatus {
        val json = StrictJson.parseObject(response, "prover runtime")
        StrictJson.requireAllowedKeys(json, setOf("version", "status", "service", "artifact_dir", "preflight_mode", "readiness_role", "auth_enabled", "routes", "circuits", "error"), setOf("version", "status", "service"), "prover runtime")
        fun text(key: String): String = if (json.has(key)) (json.get(key) as? String ?: error("Invalid runtime field")) else ""
        fun strings(key: String): Set<String> {
            if (!json.has(key)) return emptySet()
            val values = json.getJSONArray(key)
            return List(values.length()) { (values.get(it) as? String)?.takeIf(String::isNotBlank) ?: error("Invalid runtime list") }.toSet()
        }
        return ClairveilProverRuntimeStatus(
            text("version"), text("status"), text("service"), text("artifact_dir"), text("preflight_mode"), text("readiness_role"),
            if (json.has("auth_enabled")) json.get("auth_enabled") as Boolean else false,
            strings("routes"), strings("circuits"), text("error")
        )
    }
}
