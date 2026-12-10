package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.coroutines.resumeWithException

public class JavaNetPrivacyHttpTransport : PrivacyHttpTransport {
    override suspend fun get(url: String, timeoutMillis: Long): String = request(url, null, null, timeoutMillis)
    override suspend fun postJson(url: String, body: String, timeoutMillis: Long): String = request(url, body, null, timeoutMillis)

    override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String {
        require(timeoutMillis in 1..Int.MAX_VALUE.toLong() && height > 0)
        val deadlineNanos = System.nanoTime() + MILLISECONDS.toNanos(timeoutMillis)
        val expectedHeight = height.toString()
        val result = try {
            // Bound backoff and dispatcher queueing as well as the in-flight exchange.
            withTimeoutOrNull(timeoutMillis) {
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header(BLOCK_HEIGHT_HEADER, expectedHeight)
                    .build()
                retryPinnedGet(request, expectedHeight, deadlineNanos)
            }
        } catch (failure: ClairveilException) {
            currentCoroutineContext().ensureActive()
            if (deadlineNanos - System.nanoTime() > 0) throw failure
            null
        }
        currentCoroutineContext().ensureActive()
        if (result == null || deadlineNanos - System.nanoTime() <= 0) {
            throw ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Pinned privacy request timed out")
        }
        return result
    }

    private suspend fun retryPinnedGet(request: Request, expectedHeight: String, deadlineNanos: Long): String? {
        var attempt = 0
        while (deadlineNanos - System.nanoTime() > 0) {
            currentCoroutineContext().ensureActive()
            try {
                return awaitPinnedGet(request, expectedHeight, deadlineNanos)
            } catch (failure: PrivacyHttpException) {
                currentCoroutineContext().ensureActive()
                // CometBFT can expose a block before application state at that height can be queried.
                val backoff = PINNED_GET_BACKOFF_MILLIS.getOrNull(attempt++) ?: throw failure
                if (failure.status !in PINNED_GET_RETRY_STATUSES || deadlineNanos - System.nanoTime() <= MILLISECONDS.toNanos(backoff)) {
                    throw failure
                }
                delay(backoff)
            }
        }
        return null
    }

    private suspend fun awaitPinnedGet(request: Request, expectedHeight: String, deadlineNanos: Long): String =
        suspendCancellableCoroutine { continuation ->
            val call = pinnedGetClient.newCall(request)
            // Every call (including body reads) uses the same absolute deadline.
            call.timeout().deadlineNanoTime(deadlineNanos)
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val failure = if (e is PinnedHttpStatus) PrivacyHttpException(e.status) else networkFailure(e)
                    continuation.resumeWithException(failure)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        try {
                            response.use {
                                continuation.context.ensureActive()
                                verifyHeight(expectedHeight, it.headers.values(BLOCK_HEIGHT_HEADER) + it.headers.values(GRPC_BLOCK_HEIGHT_HEADER))
                                readBody(checkNotNull(it.body).byteStream(), continuation.context::ensureActive)
                            }
                        } catch (error: IOException) {
                            throw networkFailure(error)
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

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
            height?.let { connection.setRequestProperty(BLOCK_HEIGHT_HEADER, it.toString()) }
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
                    it.key.equals(BLOCK_HEIGHT_HEADER, true) || it.key.equals(GRPC_BLOCK_HEIGHT_HEADER, true)
                }.flatMap { it.value }
                verifyHeight(height.toString(), reported)
            }
            val context = currentCoroutineContext()
            connection.inputStream.use { readBody(it, context::ensureActive) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ClairveilException) {
            throw error
        } catch (error: IOException) {
            throw networkFailure(error)
        } finally { connection.disconnect() }
    }

    private fun verifyHeight(expected: String, reported: List<String>) {
        if (reported.isEmpty() || reported.any { it != expected }) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Unconfirmed Cosmos query height")
        }
    }

    private fun readBody(input: InputStream, checkActive: () -> Unit): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_RESPONSE_BYTES) {
                throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Response exceeds transport limit")
            }
            output.write(buffer, 0, count)
        }
        return output.toString("UTF-8")
    }

    private fun networkFailure(cause: IOException) =
        ClairveilException(ClairveilErrorCode.NETWORK_ERROR, "Network request failed", cause)

    private class PinnedHttpStatus(val status: Int) : IOException()

    private companion object {
        const val BLOCK_HEIGHT_HEADER = "x-cosmos-block-height"
        const val GRPC_BLOCK_HEIGHT_HEADER = "grpc-metadata-x-cosmos-block-height"
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        val PINNED_GET_BACKOFF_MILLIS = longArrayOf(250, 750)
        val PINNED_GET_RETRY_STATUSES = setOf(500, 502, 503, 504)

        val pinnedGetClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(0, MILLISECONDS)
                .readTimeout(0, MILLISECONDS)
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .addNetworkInterceptor { chain ->
                    val response = chain.proceed(chain.request())
                    if (!response.isSuccessful) {
                        // Do not let status-driven followups (such as 503 with Retry-After: 0) bypass our retry policy.
                        response.close()
                        throw PinnedHttpStatus(response.code)
                    }
                    response
                }
                .build()
        }
    }
}
