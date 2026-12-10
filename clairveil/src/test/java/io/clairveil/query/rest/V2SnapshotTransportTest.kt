package io.clairveil.query.rest

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.TimeUnit

class V2SnapshotTransportTest {
    @Test
    fun realGetAndPostTransportSendSnapshotHeightHeadersToExactRoutes(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        MockWebServer().use { server ->
            val api = HttpClairveilPrivacyApi(PrivacyRestConfig(server.url("/").toString(), f.chain))
            server.enqueue(MockResponse().setBody(f.configuration))
            api.getAuditConfigurationV2()
            assertNull(server.takeRequest().getHeader("x-cosmos-block-height"))
            server.enqueue(atHeight(20).setBody(f.record().getJSONObject("schedule").toString()))
            api.getAuditKeyScheduleV2(20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v2/audit/key_schedule", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody(f.record().getJSONObject("response").toString()))
            api.getAuditKeyV2(BigInteger.ONE, 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v2/audit/keys/1", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody(f.page(0).toString()))
            api.getPrivacyScanAtHeight(PrivacyScanCursorV1(f.chain), 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v1/privacy_scan", it.path); assertEquals("POST", it.method); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody("{\"statuses\":[]}"))
            api.checkNullifiersAtHeight(listOf(io.clairveil.core.types.Bytes32.from(ByteArray(32) { 1 })), 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v1/nullifiers", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
        }
    }

    @Test
    fun rootMetadataHeightAndQueryBlockHeightRemainIndependent(): Unit = runBlocking {
        MockWebServer().use { server ->
            val api = HttpClairveilPrivacyApi(PrivacyRestConfig(server.url("/").toString(), "fixture-chain-1"))
            val root = io.clairveil.core.types.Bytes32.from(ByteArray(31) + byteArrayOf(9))
            val commitment = io.clairveil.core.types.Bytes32.from(ByteArray(31) + byteArrayOf(7))
            server.enqueue(atHeight(20).setBody("""{"root_hex":"${root.toHex()}","snapshot_height":"11","leaf_count":"1","paths":[]}"""))
            val result = api.getCommitmentPathsAtRoot(listOf(commitment), root, stateHeight = 20)
            assertEquals(11, result.snapshotHeight.toInt())
            val request = server.takeRequest()
            assertEquals("20", request.getHeader("x-cosmos-block-height"))
            assertEquals("/clairveil/privacy/v1/commitment_paths_at_root", request.path)
            assertEquals(0, JSONObject(request.body.readUtf8()).getLong("snapshot_height").toInt())
        }
    }

    private fun atHeight(height: Int) = MockResponse().setHeader("x-cosmos-block-height", height)

    @Test fun extraNullifierRowsCannotEstablishUnspentEvidence() {
        val requested = io.clairveil.core.types.Bytes32.from(ByteArray(32) { 1 })
        val raw = """{"statuses":[{"nullifier":"${requested.toHex()}","used":false},{"nullifier":"${"ff".repeat(32)}","used":false}]}"""
        assertThrows(Exception::class.java) { HttpV2NullifierDecoder.decode(raw, listOf(requested)) }
    }

    @Test fun unacknowledgedOrConflictingHeightsAndRedirectsFailClosed() {
        MockWebServer().use { server ->
            val url = server.url("/pinned").toString()
            val transport = JavaNetPrivacyHttpTransport()
            for (response in listOf(MockResponse(), atHeight(4), atHeight(5).setHeader("grpc-metadata-x-cosmos-block-height", 4), atHeight(4).addHeader("x-cosmos-block-height", 5))) {
                server.enqueue(response.setBody("{}"))
                assertThrows(Exception::class.java) { runBlocking { transport.postJsonAtHeight(url, "{}", 5, 2000) } }
            }
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/unsigned")))
            assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.postJson(url, "{}", 2000) } }
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun pinnedGetRepeatsTheSameReadAndStopsAfterThreeAttempts(): Unit = runBlocking {
        MockWebServer().use { server ->
            val path = "/clairveil/privacy/v2/audit/configuration?fixture=1"
            val url = server.url(path).toString()
            val transport = JavaNetPrivacyHttpTransport()
            for (last in listOf(200, 500)) {
                server.enqueue(MockResponse().setResponseCode(500))
                server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
                server.enqueue(atHeight(42).setResponseCode(last).setBody("pinned"))
                if (last == 200) {
                    assertEquals("pinned", transport.getAtHeight(url, 42, 5000))
                } else {
                    val error = assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.getAtHeight(url, 42, 5000) } }
                    assertEquals(500, error.status)
                }
                repeat(3) {
                    val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals("GET", request.method)
                    assertEquals(path, request.path)
                    assertEquals("42", request.getHeader("x-cosmos-block-height"))
                }
            }
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun retriesShareOneBudgetAndNeverRelaxHeightVerificationOrApplyToOtherRequests() {
        MockWebServer().use { server ->
            val transport = JavaNetPrivacyHttpTransport()
            val url = server.url("/pinned").toString()
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(MockResponse().setResponseCode(502))
            // Enough for the 250 ms wait, not for another 750 ms wait on the same budget.
            val exhausted = assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.getAtHeight(url, 42, 900) } }
            assertEquals(502, exhausted.status)
            assertEquals(2, server.requestCount)

            server.enqueue(atHeight(41).setBody("{}"))
            val wrongHeight = assertThrows(ClairveilException::class.java) { runBlocking { transport.getAtHeight(url, 42, 5000) } }
            assertEquals(ClairveilErrorCode.MALFORMED_RESPONSE, wrongHeight.code)
            server.enqueue(MockResponse().setResponseCode(403))
            assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.getAtHeight(url, 42, 5000) } }
            server.enqueue(MockResponse().setResponseCode(500))
            assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.get(server.url("/blocks/latest").toString(), 5000) } }
            server.enqueue(MockResponse().setResponseCode(503))
            assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.postJsonAtHeight(url, "{}", 42, 5000) } }
            assertEquals(6, server.requestCount)
        }
    }

    @Test fun pinnedGetDeadlineIncludesBackoffHeadersAndStalledBody() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            // Each network phase could complete within its own socket timeout, but not the total budget.
            server.enqueue(
                atHeight(42).setHeadersDelay(1_350, TimeUnit.MILLISECONDS)
                    .setBody("pinned").setBodyDelay(2_200, TimeUnit.MILLISECONDS)
            )
            val url = server.url("/pinned").toString()
            val start = System.nanoTime()
            val error = assertThrows(ClairveilException::class.java) {
                runBlocking { JavaNetPrivacyHttpTransport().getAtHeight(url, 42, 2_400) }
            }
            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertEquals(ClairveilErrorCode.NETWORK_ERROR, error.code)
            assertEquals("Pinned privacy request timed out", error.message)
            // Leave generous scheduling headroom, but rule out waiting for the second socket timeout.
            assertTrue("Pinned get returned after ${elapsedMillis}ms", elapsedMillis < 3_300)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun cancelledPinnedGetDoesNotStartAnotherAttempt(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeadersDelay(1, TimeUnit.SECONDS))
            val url = server.url("/pinned").toString()
            val attempt = async { JavaNetPrivacyHttpTransport().getAtHeight(url, 42, 5000) }
            assertNotNull(withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) })
            attempt.cancelAndJoin()
            assertTrue(attempt.isCancelled)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun cancellingPinnedGetClosesItsActiveSocket(): Unit = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5_000
            val bodyStarted = CompletableDeferred<Unit>()
            val peer = async(Dispatchers.IO) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val requestHeaders = generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                    assertTrue(requestHeaders.any { it.equals("x-cosmos-block-height: 42", ignoreCase = true) })
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Length: 8\r\nx-cosmos-block-height: 42\r\n\r\n{".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                    bodyStarted.complete(Unit)
                    // Send nothing more: cancellation must interrupt the read rather than wait for the deadline.
                    try {
                        assertEquals(-1, input.read())
                    } catch (_: SocketException) {
                        // The peer may reset instead of sending EOF if it cancels before reading the body prefix.
                    }
                }
            }
            val attempt = async {
                JavaNetPrivacyHttpTransport().getAtHeight("http://127.0.0.1:${server.localPort}/pinned", 42, 30_000)
            }
            withTimeout(5_000) { bodyStarted.await() }
            attempt.cancelAndJoin()
            assertTrue(attempt.isCancelled)
            peer.await()
        }
    }

    @Test
    fun decoderPreservesUnsignedEpochAndRejectsTruncationMalformedFlagsAndLegacyEnvelopes(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val cursor = PrivacyScanCursorV1(f.chain)
        val page = f.page(0)
        for (key in listOf("summaries", "outputs")) page.getJSONArray(key).getJSONObject(0).put("audit_key_epoch", "18446744073709551615")
        f.scanOverride = page.toString()
        assertEquals(BigInteger("18446744073709551615"), f.api.getPrivacyScanAtHeight(cursor, 20).summaries.single().auditEpoch)
        for (key in listOf("output_index", "leaf_index", "user_privacy_policy")) {
            val invalid = f.page(0)
            invalid.getJSONArray("outputs").getJSONObject(0).put(key, "18446744073709551615")
            f.scanOverride = invalid.toString()
            assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        }
        for (key in listOf("has_more", "outputs", "scan_schema_version")) {
            f.scanOverride = f.page(0).put(key, 1).toString()
            assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        }
        val invalid = f.page(0)
        invalid.getJSONArray("outputs").getJSONObject(0).put("encrypted_note", "AA==")
        f.scanOverride = invalid.toString()
        assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        f.scanOverride = f.page(0).put("next_cursor", JSONObject().put("height", "-1")).toString()
        assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
    }
}
