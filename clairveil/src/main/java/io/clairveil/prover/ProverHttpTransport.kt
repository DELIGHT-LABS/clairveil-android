package io.clairveil.prover

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

public interface ProverHttpTransport {
    public suspend fun getJson(
        url: String,
        headers: Map<String, String>,
        timeoutMillis: Long,
        acceptedStatusCodes: Set<Int> = setOf(200)
    ): String = throw ClairveilException(
        ClairveilErrorCode.UNSUPPORTED_OPERATION,
        "Prover HTTP transport does not support GET"
    )

    public suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>,
        timeoutMillis: Long
    ): String
}

public class JavaNetProverHttpTransport : ProverHttpTransport {
    override suspend fun getJson(
        url: String,
        headers: Map<String, String>,
        timeoutMillis: Long,
        acceptedStatusCodes: Set<Int>
    ): String = requestJson(
        url = url,
        method = "GET",
        body = null,
        headers = headers,
        timeoutMillis = timeoutMillis,
        acceptedStatusCodes = acceptedStatusCodes
    )

    override suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>,
        timeoutMillis: Long
    ): String = requestJson(
        url = url,
        method = "POST",
        body = body,
        headers = headers,
        timeoutMillis = timeoutMillis,
        acceptedStatusCodes = (200..299).toSet()
    )

    private fun requestJson(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
        timeoutMillis: Long,
        acceptedStatusCodes: Set<Int>
    ): String {
        val endpoint = validateEndpoint(url)
        val connection = (endpoint.openConnection() as HttpURLConnection)
        return try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeoutMillis.toInt()
            connection.readTimeout = timeoutMillis.toInt()
            connection.doOutput = body != null
            if (body != null) connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body)
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use(::readBounded)?.toString(Charsets.UTF_8).orEmpty()
            if (code !in acceptedStatusCodes) {
                val error = ProverJson.decodeHttpError(response, code)
                throw ClairveilProverHttpException(statusCode = code, error = error)
            }
            response
        } catch (e: ClairveilException) {
            throw e
        } catch (e: Exception) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Prover request failed", e)
        } finally {
            connection.disconnect()
        }
    }

    private fun validateEndpoint(value: String): URL {
        val endpoint = try {
            URL(value)
        } catch (cause: Exception) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Prover endpoint must be an absolute URL", cause)
        }
        val scheme = endpoint.protocol.lowercase()
        val host = endpoint.host.lowercase()
        val loopback = host == "localhost" || host == "::1" || host.startsWith("127.")
        if (scheme != "https" && !(scheme == "http" && loopback)) {
            throw ClairveilException(
                ClairveilErrorCode.NETWORK_ERROR,
                "Prover endpoint requires HTTPS unless it uses a loopback host"
            )
        }
        return endpoint
    }

    private fun readBounded(stream: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > MAX_RESPONSE_BYTES) {
                throw ClairveilException(
                    ClairveilErrorCode.MALFORMED_RESPONSE,
                    "Prover response exceeds $MAX_RESPONSE_BYTES bytes"
                )
            }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private companion object {
        private const val MAX_RESPONSE_BYTES = 1 shl 20
    }
}
