package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

public class JavaNetPrivacyHttpTransport : PrivacyHttpTransport {
    override suspend fun get(url: String, timeoutMillis: Long): String = request(url, null, null, timeoutMillis)
    override suspend fun postJson(url: String, body: String, timeoutMillis: Long): String = request(url, body, null, timeoutMillis)
    override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String =
        request(url, null, height, timeoutMillis)
    override suspend fun postJsonAtHeight(url: String, body: String, height: Long, timeoutMillis: Long): String =
        request(url, body, height, timeoutMillis)

    private suspend fun request(url: String, body: String?, height: Long?, timeout: Long): String = withContext(Dispatchers.IO) {
        require(timeout in 1..Int.MAX_VALUE.toLong() && (height == null || height > 0))
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = timeout.toInt()
            connection.readTimeout = timeout.toInt()
            connection.setRequestProperty("Accept", "application/json")
            height?.let { connection.setRequestProperty("x-cosmos-block-height", it.toString()) }
            if (body != null) {
                val bytes = body.encodeToByteArray()
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            if (status !in 200..299) throw PrivacyHttpException(status)
            if (height != null) {
                val reported = connection.headerFields.entries.filter {
                    it.key.equals("x-cosmos-block-height", true) || it.key.equals("grpc-metadata-x-cosmos-block-height", true)
                }.flatMap { it.value }
                if (reported.isEmpty() || reported.any { it != height.toString() }) {
                    throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Unconfirmed Cosmos query height")
                }
            }
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RESPONSE_BYTES) {
                        throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Response exceeds transport limit")
                    }
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ClairveilException) {
            throw error
        } catch (error: java.io.IOException) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Network request failed", error)
        } finally { connection.disconnect() }
    }

    private companion object { const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024 }
}
