package io.clairveil.prover

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

public class JavaNetProverHttpTransport : ProverHttpTransport {
    override suspend fun getJson(url: String, headers: Map<String, String>, timeoutMillis: Long, acceptedStatusCodes: Set<Int>): String =
        withContext(Dispatchers.IO) { request(url, null, headers, timeoutMillis, acceptedStatusCodes) }

    override suspend fun postJsonBytes(url: String, body: ByteArray, headers: Map<String, String>, timeoutMillis: Long): String =
        withContext(Dispatchers.IO) { request(url, body, headers, timeoutMillis, setOf(200)) }

    private fun request(url: String, body: ByteArray?, headers: Map<String, String>, timeoutMillis: Long, accepted: Set<Int>): String {
        val uri = URI(url)
        val host = uri.host?.removeSurrounding("[", "]")?.lowercase()
        require(uri.isAbsolute && host != null && uri.rawUserInfo == null && uri.rawFragment == null)
        require(uri.scheme == "https" || uri.scheme == "http" && host in setOf("localhost", "127.0.0.1", "::1"))
        require(timeoutMillis in 1..Int.MAX_VALUE.toLong())
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.connectTimeout = timeoutMillis.toInt()
            connection.readTimeout = timeoutMillis.toInt()
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            if (body != null) {
                require(body.size <= 8 * 1024 * 1024)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val bytes = stream?.use { it.readBytesBounded() } ?: ByteArray(0)
            return try {
                val response = bytes.toString(Charsets.UTF_8)
                if (status !in accepted) throw ClairveilProverHttpException(status, ProverJson.decodeHttpError(response, status))
                response
            } finally { bytes.fill(0) }
        } catch (error: ClairveilException) {
            throw error
        } catch (_: Exception) {
            // Network/server exceptions can carry request fragments. Do not attach their arbitrary text.
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Prover HTTP request failed")
        } finally { connection.disconnect() }
    }

    private fun java.io.InputStream.readBytesBounded(): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        try {
            while (true) {
                val count = read(buffer)
                if (count < 0) break
                if (output.size() + count > 1024 * 1024) throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Prover response exceeds limit")
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        } finally { buffer.fill(0) }
    }
}
