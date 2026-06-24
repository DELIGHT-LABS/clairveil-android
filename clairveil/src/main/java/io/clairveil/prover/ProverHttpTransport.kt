package io.clairveil.prover

import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

public interface ProverHttpTransport {
    public suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>,
        timeoutMillis: Long
    ): String
}

public class JavaNetProverHttpTransport : ProverHttpTransport {
    override suspend fun postJson(
        url: String,
        body: String,
        headers: Map<String, String>,
        timeoutMillis: Long
    ): String {
        val connection = (URL(url).openConnection() as HttpURLConnection)
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = timeoutMillis.toInt()
            connection.readTimeout = timeoutMillis.toInt()
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body)
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw ClairveilException(
                    ClairveilErrorCode.NETWORK_ERROR,
                    "Prover request failed with HTTP $code: ${response.take(240)}"
                )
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
}
