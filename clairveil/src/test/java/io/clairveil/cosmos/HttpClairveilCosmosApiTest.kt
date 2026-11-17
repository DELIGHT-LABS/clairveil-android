package io.clairveil.cosmos

import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.query.HttpClairveilCosmosApi
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpClairveilCosmosApiTest {
    @Test
    fun broadcastWaitsForCommittedTransactionResult() = runSuspend {
        val server = MockWebServer()
        val hash = "AB".repeat(32)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"tx_response":{"txhash":"$hash","height":"0","code":0}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"tx_response":{"txhash":"$hash","height":"12","code":0}}""")
        )
        server.start()
        try {
            val api =
                HttpClairveilCosmosApi(
                    config(server.url("/").toString()),
                    timeoutMillis = 2_000
                )

            var acceptedHash: String? = null
            val result = api.broadcastTx(byteArrayOf(1, 2, 3)) { hash ->
                assertEquals(1, server.requestCount)
                acceptedHash = hash
            }
            assertEquals(result.txHash, acceptedHash)

            assertEquals(12L, result.height)
            val broadcast = server.takeRequest()
            assertTrue(broadcast.body.readUtf8().contains("BROADCAST_MODE_SYNC"))
            assertEquals("/cosmos/tx/v1beta1/txs/$hash", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test fun malformedReceiptCannotBecomeAnAcceptedSuccess() {
        MockWebServer().use { server ->
            val api = HttpClairveilCosmosApi(config(server.url("/").toString()))
            val valid = org.json.JSONObject().put("txhash", "aa".repeat(32)).put("height", "15")
            for (code in listOf(null, "bad", org.json.JSONObject.NULL, true, -1, 0.5, 4294967296L)) {
                server.enqueue(MockResponse().setBody(org.json.JSONObject().put("tx_response", valid.put("code", code)).toString()))
                assertThrows(Exception::class.java) { runBlocking { api.broadcastTx(byteArrayOf(1)) { org.junit.Assert.fail("accepted invalid response") } } }
            }
            assertEquals(7, server.requestCount)
        }
    }

    @Test fun lookupRequiresTheRequestedHashAndACommittedHeight() {
        MockWebServer().use { server ->
            val api = HttpClairveilCosmosApi(config(server.url("/").toString()))
            val hash = "ab".repeat(32)
            for ((returned, height) in listOf("ff".repeat(32) to 8, hash to 0)) {
                server.enqueue(MockResponse().setBody("""{"tx_response":{"txhash":"$returned","height":"$height","code":0}}"""))
                assertThrows(Exception::class.java) { runBlocking { api.getCommittedTx(hash) } }
            }
            server.enqueue(MockResponse().setResponseCode(404))
            val missing = assertThrows(io.clairveil.query.rest.PrivacyHttpException::class.java) { runBlocking { api.getCommittedTx(hash) } }
            assertEquals(404, missing.status)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun refusesWrongSigningAccountAndDoesNotFallbackOnInvalidResponses() {
        MockWebServer().use { server ->
            val api = HttpClairveilCosmosApi(config(server.url("/").toString()))
            server.enqueue(MockResponse().setBody("""{"info":{"address":"another","account_number":"1","sequence":"0"}}"""))
            assertThrows(Exception::class.java) { runBlocking { api.getAccountInfo("requested") } }
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setBody("""{"account":{"base_account":{"address":"requested","account_number":"1","sequence":"0"}}}"""))
            assertEquals(1, runBlocking { api.getAccountInfo("requested") }.accountNumber)
            assertEquals(3, server.requestCount)
        }
    }

    private fun config(endpoint: String) = ClairveilCosmosConfig(endpoint, "test-chain", "test", denom = "utest", feeAmount = "1utest", gasLimit = 100_000)
    private fun <T> runSuspend(block: suspend () -> T): T = runBlocking { block() }
}
