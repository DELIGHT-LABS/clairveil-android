package io.clairveil.evm

import io.clairveil.evm.rpc.JavaNetEvmRpcClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class JavaNetEvmRpcClientTest {
    private val hash = "0x" + "ab".repeat(32)
    private fun reply(value: Any, id: Int = 1) = MockResponse().setBody(JSONObject().put("id", id).put("jsonrpc", "2.0").put("result", value).toString())

    @Test fun rejectsNoncanonicalQuantitiesWrongRpcIdsAndOverflow() {
        MockWebServer().use { server ->
            val rpc = JavaNetEvmRpcClient(server.url("/").toString())
            for (value in listOf("", "0x", "0x00", "0x-1", "0x8000000000000000", "0x" + "a".repeat(65))) {
                server.enqueue(reply(value))
                assertThrows(Exception::class.java) { runBlocking { rpc.getBlockNumber() } }
            }
            server.enqueue(reply("0x1", id = 2))
            assertThrows(Exception::class.java) { runBlocking { rpc.getChainId() } }
            server.enqueue(reply("0x1f"))
            assertEquals(31L, runBlocking { rpc.getBlockNumber() })
        }
    }

    @Test fun malformedReceiptCannotConfirmAndCancellationAfterAcceptanceDoesNotResend() {
        MockWebServer().use { server ->
            val rpc = JavaNetEvmRpcClient(server.url("/").toString(), receiptPolls = 1)
            server.enqueue(reply(hash))
            server.enqueue(reply(JSONObject().put("transactionHash", "0x" + "ff".repeat(32)).put("status", "0x1").put("blockNumber", "0x12")))
            var accepted = 0
            assertThrows(Exception::class.java) { runBlocking { rpc.sendRawTransaction(byteArrayOf(1)) { accepted++ } } }
            assertEquals(1, accepted)
            assertEquals("eth_sendRawTransaction", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
            assertEquals("eth_getTransactionReceipt", JSONObject(server.takeRequest().body.readUtf8()).getString("method"))
            server.enqueue(reply(hash))
            assertThrows(CancellationException::class.java) { runBlocking { rpc.sendRawTransaction(byteArrayOf(1)) { throw CancellationException("cancelled") } } }
            assertEquals(3, server.requestCount)
        }
    }
}
