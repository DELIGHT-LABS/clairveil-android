package io.clairveil.prover

import io.clairveil.core.ClairveilException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ProverHttpTransportTest {
    @Test
    fun preservesCanonicalBusyError() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(429).setBody(
                """{"version":"v1","code":"busy","message":"capacity unavailable","retryable":true}"""
            )
        )
        server.start()
        try {
            val error = assertThrows(ClairveilProverHttpException::class.java) {
                runSuspend {
                    JavaNetProverHttpTransport().postJson(
                        url = server.url("/v1/prover/deposit").toString(),
                        body = "{}",
                        headers = emptyMap(),
                        timeoutMillis = 1_000
                    )
                }
            }
            assertEquals(429, error.statusCode)
            assertEquals(ClairveilProverHttpErrorCode.BUSY, error.error.code)
            assertTrue(error.retryable)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun preservesProofFailureAsNonRetryableHttp500() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(500).setBody(
                """{"version":"v1","code":"proof_failed","message":"proof generation failed"}"""
            )
        )
        server.start()
        try {
            val error = assertThrows(ClairveilProverHttpException::class.java) {
                runSuspend {
                    JavaNetProverHttpTransport().postJson(
                        url = server.url("/v1/prover/deposit").toString(),
                        body = "{}",
                        headers = emptyMap(),
                        timeoutMillis = 1_000
                    )
                }
            }
            assertEquals(500, error.statusCode)
            assertEquals(ClairveilProverHttpErrorCode.PROOF_FAILED, error.error.code)
            assertFalse(error.retryable)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsPlainHttpForNonLoopbackProver() {
        assertThrows(ClairveilException::class.java) {
            runSuspend {
                JavaNetProverHttpTransport().postJson(
                    url = "http://prover.example/v1/prover/deposit",
                    body = "{}",
                    headers = emptyMap(),
                    timeoutMillis = 1_000
                )
            }
        }
    }

    @Test
    fun healthAndReadinessExposeConfiguredProverInventory() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"version":"v1","status":"ok","service":"clairveil-proverd","routes":["/healthz","/readyz","/v1/prover/deposit"],"circuits":["deposit-v1"]}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(503).setBody(
                """{"version":"v1","status":"unavailable","service":"clairveil-proverd","routes":["/healthz","/readyz","/v1/prover/deposit"],"circuits":["deposit-v1"],"error":"artifacts unavailable"}"""
            )
        )
        server.start()
        try {
            val client = HttpClairveilProverClient(server.url("/").toString())

            val health = runSuspend { client.health() }
            val readiness = runSuspend { client.readiness() }

            assertTrue(health.supportsDeposit)
            assertFalse(health.supportsTransfer)
            assertEquals("unavailable", readiness.status)
            assertFalse(readiness.isReady)
            assertEquals("artifacts unavailable", readiness.error)
        } finally {
            server.shutdown()
        }
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Any? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            }
        )
        @Suppress("UNCHECKED_CAST")
        return (outcome as Result<T>).getOrThrow()
    }
}
