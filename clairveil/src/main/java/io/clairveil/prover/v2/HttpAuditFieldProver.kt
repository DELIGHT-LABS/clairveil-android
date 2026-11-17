package io.clairveil.prover.v2

import io.clairveil.prover.ClairveilProverHttpException
import io.clairveil.prover.ClairveilProverRuntimeStatus
import io.clairveil.prover.JavaNetProverHttpTransport
import io.clairveil.prover.ProverHttpTransport
import io.clairveil.prover.ProverJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URI

/** Explicitly trusted witness recipient. No redirects, retry, alternate endpoint or legacy fallback. */
public class HttpAuditFieldProver(
    baseUrl: String,
    private val transport: ProverHttpTransport = JavaNetProverHttpTransport(),
    private val authTokenProvider: (() -> String?)? = null,
    private val timeoutMillis: Long = 120000,
    private val runtimeTimeoutMillis: Long = 10000
) : AuditFieldProver {
    private val endpoint = URI(baseUrl).also {
        val host = it.host?.removeSurrounding("[", "]")?.lowercase()
        require(it.isAbsolute && host != null && it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null)
        require(it.scheme == "https" || it.scheme == "http" && host in setOf("localhost", "127.0.0.1", "::1")) { "Trusted prover requires HTTPS except explicit loopback development" }
        require(it.rawPath.isNullOrEmpty() || it.rawPath == "/") { "Prover base URL must be an origin" }
        require(timeoutMillis in 1..Int.MAX_VALUE.toLong() && runtimeTimeoutMillis in 1..Int.MAX_VALUE.toLong())
    }.toString().trimEnd('/')

    override suspend fun prove(request: AuditFieldProofRequest): UnverifiedAuditProof {
        currentCoroutineContext().ensureActive()
        val ready = readiness()
        require(ready.isReady && ready.supportsAuditField) { "Prover does not advertise ready audit-field support" }
        currentCoroutineContext().ensureActive()
        val body = AuditFieldProofJson.encode(request)
        return try {
            val response = safeHttp { withContext(Dispatchers.IO) { transport.postJsonBytes("$endpoint$ROUTE", body, headers(), timeoutMillis) } }
            currentCoroutineContext().ensureActive()
            safeHttp { AuditFieldProofJson.decode(response).also { it.requireBinding(request) } }
        } finally { body.fill(0) }
    }
    public suspend fun health(): ClairveilProverRuntimeStatus = status("/healthz", setOf(200))
    public suspend fun readiness(): ClairveilProverRuntimeStatus = status("/readyz", setOf(200, 503))
    private suspend fun status(path: String, accepted: Set<Int>): ClairveilProverRuntimeStatus =
        ProverJson.decodeRuntimeStatus(safeHttp { withContext(Dispatchers.IO) { transport.getJson(endpoint + path, headers(), runtimeTimeoutMillis, accepted) } })
    private suspend fun <T> safeHttp(block: suspend () -> T): T = try { block() } catch (error: ClairveilProverHttpException) {
        // A trusted prover may accidentally echo witness content. Never retain its arbitrary message/cause.
        throw ClairveilProverHttpException(error.statusCode, error.error.copy(message = "Audit-field prover request rejected"))
    } catch (error: kotlinx.coroutines.CancellationException) {
        throw error
    } catch (_: Exception) {
        throw io.clairveil.core.error.ClairveilException(io.clairveil.core.error.ClairveilErrorCode.INVALID_PROVER_RESPONSE, "Audit-field prover request or response failed")
    }
    private fun headers(): Map<String, String> {
        val token = authTokenProvider?.invoke()?.takeIf { it.isNotBlank() }
        require(token == null || token.none { it.code < 0x20 || it.code == 0x7f }) { "Invalid bearer token" }
        return if (token == null) mapOf("Cache-Control" to "no-store") else mapOf("Authorization" to "Bearer $token", "Cache-Control" to "no-store")
    }
    public companion object { public const val ROUTE: String = "/v2/prover/audit-field" }
}
