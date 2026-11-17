package io.clairveil.prover.v2

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.prover.ClairveilProverHttpException
import io.clairveil.prover.ProverHttpTransport
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpAuditFieldProverTest {
    private val ready = """{"version":"v1","status":"ready","service":"clairveil-proverd","routes":["/v2/prover/audit-field"],"circuits":["audit-field-v1"]}"""

    @Test
    fun allCircuitsUseOnlyTheV2RouteWithBase64WitnessAndPinnedAuth(): Unit = runBlocking {
        val f = V2ProofFixture()
        MockWebServer().use { server ->
            val client = HttpAuditFieldProver(server.url("/").toString(), authTokenProvider = { "fixture-token" })
            for (kind in AuditKind.entries) f.prepared(kind).use { p ->
                AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                    server.enqueue(MockResponse().setBody(ready))
                    server.enqueue(MockResponse().setBody(f.response(kind)))
                    val proof = client.prove(request)
                    assertEquals(p.publicInputs.fields, proof.publicInputs)
                    assertEquals("/readyz", server.takeRequest().path)
                    server.takeRequest().let {
                        assertEquals("POST", it.method); assertEquals("/v2/prover/audit-field", it.path)
                        assertEquals("Bearer fixture-token", it.getHeader("Authorization"))
                        assertEquals("no-store", it.getHeader("Cache-Control"))
                        assertEquals(f.case(kind).getJSONObject("request").getString("witness"), JSONObject(it.body.readUtf8()).getString("witness"))
                    }
                }
            }
        }
    }

    @Test
    fun ownedWireBodyIsWipedOnSuccessAndFailureWithoutStringTransportFallback(): Unit = runBlocking {
        val f = V2ProofFixture(); var escaped: ByteArray? = null; var fail = false
        val transport = object : ProverHttpTransport {
            override suspend fun getJson(url: String, headers: Map<String, String>, timeoutMillis: Long, acceptedStatusCodes: Set<Int>) = ready
            override suspend fun postJsonBytes(url: String, body: ByteArray, headers: Map<String, String>, timeoutMillis: Long): String {
                escaped = body
                if (fail) error("offline")
                return f.response(AuditKind.DEPOSIT)
            }
        }
        val client = HttpAuditFieldProver("https://prover.example.invalid", transport)
        for (failed in listOf(false, true)) f.prepared(AuditKind.DEPOSIT).use { p ->
            fail = failed
            AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                if (fail) assertThrows(Exception::class.java) { runBlocking { client.prove(request) } } else client.prove(request)
                assertTrue(escaped!!.all { it == 0.toByte() })
            }
        }
    }

    @Test
    fun redirectsAndServerMessagesCannotLeakWitnessOrCauseRetries(): Unit = runBlocking {
        val f = V2ProofFixture()
        MockWebServer().use { server ->
            val client = HttpAuditFieldProver(server.url("/").toString())
            f.prepared(AuditKind.DEPOSIT).use { p ->
                AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                    server.enqueue(MockResponse().setBody(ready)); server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/stolen"))
                    assertThrows(Exception::class.java) { runBlocking { client.prove(request) } }
                    assertEquals(2, server.requestCount)
                    server.takeRequest(); server.takeRequest()
                    server.enqueue(MockResponse().setBody(ready))
                    server.enqueue(MockResponse().setResponseCode(400).setBody("""{"version":"v1","code":"invalid_request","message":"SECRET_WITNESS_ECHO"}"""))
                    val error = assertThrows(ClairveilProverHttpException::class.java) { runBlocking { client.prove(request) } }
                    assertEquals(400, error.statusCode)
                    assertFalse(error.toString().contains("SECRET_WITNESS_ECHO"))
                    assertEquals(4, server.requestCount)
                }
            }
        }
    }

    @Test
    fun unsafeEndpointsBadAuthAndUnreadyServersFailBeforePosting(): Unit = runBlocking {
        for (url in listOf("http://remote.example", "https://user:pw@example.com", "https://example.com/?token=x", "https://example.com/#secret", "https://example.com/nested", "http://127.example.com")) {
            assertThrows(Exception::class.java) { HttpAuditFieldProver(url) }
        }
        val f = V2ProofFixture()
        MockWebServer().use { server ->
            f.prepared(AuditKind.DEPOSIT).use { p ->
                AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                    server.enqueue(MockResponse().setBody(JSONObject(ready).put("status", "unavailable").toString()))
                    assertThrows(Exception::class.java) { runBlocking { HttpAuditFieldProver(server.url("/").toString()).prove(request) } }
                    assertEquals(1, server.requestCount)
                    assertThrows(Exception::class.java) { runBlocking { HttpAuditFieldProver(server.url("/").toString(), authTokenProvider = { "bad\r\ntoken" }).prove(request) } }
                    assertEquals(1, server.requestCount)
                }
            }
        }
    }

    @Test
    fun malformedServerResponsesCannotExposeEchoedWitnessThroughMessagesOrCauses(): Unit = runBlocking {
        val f = V2ProofFixture()
        MockWebServer().use { server ->
            val client = HttpAuditFieldProver(server.url("/").toString())
            f.prepared(AuditKind.DEPOSIT).use { p ->
                AuditFieldProofRequest.create(p, f.witness(p)).use { request ->
                    for (status in listOf(200, 400)) {
                        server.enqueue(MockResponse().setBody(ready))
                        server.enqueue(MockResponse().setResponseCode(status).setBody("""{"SECRET_WITNESS_ECHO":"x","SECRET_WITNESS_ECHO":"y"}"""))
                        val error = assertThrows(Exception::class.java) { runBlocking { client.prove(request) } }
                        assertFalse(error.stackTraceToString().contains("SECRET_WITNESS_ECHO"))
                    }
                }
            }
            assertEquals(4, server.requestCount)
        }
    }
}
