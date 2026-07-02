package io.clairveil.cosmos

import io.clairveil.core.Bytes32
import io.clairveil.core.NormalizedPrivacyEvent
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class HttpClairveilCosmosApiTest {
    @Test
    fun merklePathPadsShortFieldElementsToBytes32() = runSuspend {
        val shortRoot = "4facc0b7a9aa8294d7f698b9bfaa804ab22c2127d406bb91224526bd567b23"
        val root = "00$shortRoot"
        val fullSibling = "2c871b3e2ada2276e1a23a0c88db4b2b6e6f188e5d97da4e3c173f1861377e95"
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "path": ["00", "0f", "$fullSibling"],
                      "path_helper": [0, 1, 0],
                      "root": "$shortRoot"
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"found": true, "leaf_index": "7"}""")
        )
        server.start()
        try {
            val api = HttpClairveilCosmosApi(
                ClairveilCosmosConfig(
                    restEndpoint = server.url("/").toString(),
                    chainId = "test-chain",
                    accountPrefix = "maroo",
                    shieldedAddressPrefix = "clairs",
                    denom = "aokrw",
                    displayExponent = 18
                )
            )

            val path = api.getMerklePath(Bytes32.fromHex("22f002df560b8a5d57157194b4cee1d2737e14d8ca4620acf173081a59ad6cc8"))

            assertEquals(root, path.root.toHex())
            assertEquals(7L, path.leafIndex)
            assertEquals(List(32) { 0.toByte() }, path.siblings[0].toByteArray().toList())
            assertEquals("0".repeat(63) + "f", path.siblings[1].toHex())
            assertEquals(fullSibling, path.siblings[2].toHex())
            assertEquals(listOf(0, 1, 0), path.pathHelper)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun eventsRequestIncludesWithdrawAndParsesWithdrawNullifier() = runSuspend {
        val nullifier = "18bb070740c78deb7f2ad3b966618a19765d2b514db851ec16dd6c8dd1bcf0f0"
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "events": [
                        {
                          "type": "withdraw",
                          "height": "12",
                          "tx_hash": "0xwithdraw",
                          "attributes": [
                            { "key": "nullifier", "value": "$nullifier" }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val api = HttpClairveilCosmosApi(
                ClairveilCosmosConfig(
                    restEndpoint = server.url("/").toString(),
                    chainId = "test-chain",
                    accountPrefix = "maroo",
                    shieldedAddressPrefix = "clairs",
                    denom = "aokrw",
                    displayExponent = 18
                )
            )

            val page = api.getEvents(CosmosScanCursor(height = 0, limit = 50))
            val request = server.takeRequest()

            assertTrue(request.requestUrl?.queryParameterValues("event_types").orEmpty().contains("withdraw"))
            val event = page.events.single() as NormalizedPrivacyEvent.ShieldedTransfer
            assertEquals(12L, event.heightOrBlock)
            assertEquals("0xwithdraw", event.txHash)
            assertEquals(Bytes32.fromHex(nullifier), event.nullifiers.single())
            assertTrue(event.commitments.isEmpty())
            assertTrue(event.encryptedNotes.isEmpty())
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
