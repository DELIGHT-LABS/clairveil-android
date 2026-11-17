package io.clairveil.prover

/** Witness bodies must remain byte buffers and must never be logged, retried or redirected. */
public interface ProverHttpTransport {
    public suspend fun getJson(url: String, headers: Map<String, String>, timeoutMillis: Long, acceptedStatusCodes: Set<Int> = setOf(200)): String
    public suspend fun postJsonBytes(url: String, body: ByteArray, headers: Map<String, String>, timeoutMillis: Long): String
}
