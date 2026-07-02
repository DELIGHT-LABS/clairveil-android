package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.ScanCursor
import io.clairveil.core.TxResult
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.CosmosAccountInfo
import io.clairveil.cosmos.CosmosChainReport
import io.clairveil.cosmos.CosmosEventPage
import io.clairveil.cosmos.CosmosScanCursor
import io.clairveil.cosmos.CosmosTxResult
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilEvmClientTest {
    @Test
    fun sendRawTransactionDoesNotUseSuccessfulEthCallReturnAsRevertReason() = runSuspend {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":"0xabc"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","id":1,"result":{"status":"0x0","blockNumber":"0x1"}}"""
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """
                {
                  "jsonrpc": "2.0",
                  "id": 1,
                  "result": {
                    "from": "0x1000000000000000000000000000000000000101",
                    "to": "0x100000000000000000000000000000000000000b",
                    "input": "0x68a36263",
                    "value": "0x0",
                    "gas": "0x4c4b40",
                    "gasPrice": "0x1"
                  }
                }
                """.trimIndent()
            )
        )
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","id":1,"result":"0x0000000000000000000000000000000000000000000000000000000000000001"}"""
            )
        )

        try {
            val client = JavaNetEvmRpcClient(server.url("/").toString(), receiptPolls = 1)
            client.sendRawTransaction(byteArrayOf(1))
            fail("Expected reverted transaction to throw")
        } catch (error: ClairveilException) {
            assertEquals("EVM transaction reverted: 0xabc", error.message)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun sendRawTransactionUsesFailureResolverForRevertedReceipt() = runSuspend {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":"0xabc"}"""))
        server.enqueue(
            MockResponse().setBody(
                """{"jsonrpc":"2.0","id":1,"result":{"status":"0x0","blockNumber":"0x1"}}"""
            )
        )

        try {
            val client = JavaNetEvmRpcClient(
                rpcUrl = server.url("/").toString(),
                receiptPolls = 1,
                receiptPollDelayMillis = 0,
                failureResolver = EvmTransactionFailureResolver { txHash, receiptJson ->
                    assertEquals("0xabc", txHash)
                    assertTrue(receiptJson.contains("blockNumber"))
                    "failed to lock tokens"
                }
            )
            client.sendRawTransaction(byteArrayOf(1))
            fail("Expected reverted transaction to throw")
        } catch (error: ClairveilException) {
            assertEquals("EVM transaction reverted: 0xabc: failed to lock tokens", error.message)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun scanEventsUsesEvmRpcLogsAndTransactionInput() = runSuspend {
        val commitment = bytes32(0x21)
        val encryptedNote = encryptedNote(0x31)
        val call = ClairveilEvmPrecompileAbiAdapter().encodeDeposit(
            DepositSubmitRequest(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = commitment,
                encryptedNote = encryptedNote
            )
        )
        val txHash = "0xabc"
        val caller = "0x1000000000000000000000000000000000000101"
        val rpc = RecordingRpc(
            latestBlock = 25,
            logs = listOf(
                EvmLogEntry(
                    address = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
                    topics = listOf(
                        ClairveilEvmPrecompileAbi.depositEventTopic,
                        ByteArray(12) + Hex.decode(caller)
                    ),
                    data = encodeStringAndBytes("7utest", commitment.toByteArray()),
                    blockNumber = 12,
                    transactionHash = txHash,
                    logIndex = 0
                )
            ),
            txInputs = mapOf(txHash to call.data)
        )
        val client = ClairveilEvmClient.create(
            config = ClairveilEvmConfig(
                rpcUrl = "https://rpc.example",
                restEndpoint = "https://rest.example",
                chainId = "test-chain",
                accountPrefix = "test",
                shieldedAddressPrefix = "clairs",
                denom = "utest",
                displayExponent = 6,
                deploymentBlock = 10,
                scanBlockRange = 5,
                requirePrivacyDeploymentSignal = false
            ),
            rpc = rpc,
            signer = NoopSigner,
            api = ThrowingCosmosApi
        )

        val page = client.scanEvents(ScanCursor(chainId = "test-chain"))

        assertEquals(1, rpc.logRequests.size)
        assertEquals(10L, rpc.logRequests.single().fromBlock)
        assertEquals(14L, rpc.logRequests.single().toBlock)
        assertEquals(ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS, rpc.logRequests.single().address)
        assertEquals(15L, page.nextCursor?.heightOrBlock)
        assertEquals(1, page.events.size)

        val event = page.events.single() as NormalizedPrivacyEvent.Deposit
        assertEquals(12L, event.heightOrBlock)
        assertEquals(txHash, event.txHash)
        assertEquals(commitment, event.commitment)
        assertArrayEquals(encryptedNote.nonce, event.encryptedNote.nonce)
        assertArrayEquals(encryptedNote.ciphertext, event.encryptedNote.ciphertext)
    }

    @Test
    fun scanEventsFallsBackToRestRawCalldata() = runSuspend {
        val commitment = bytes32(0x41)
        val encryptedNote = encryptedNote(0x51)
        val call = ClairveilEvmPrecompileAbiAdapter().encodeDeposit(
            DepositSubmitRequest(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(9),
                commitment = commitment,
                encryptedNote = encryptedNote
            )
        )
        val embeddedRaw = byteArrayOf(0x02, 0x7f) + call.data + byteArrayOf(0x01, 0x02, 0x03)
        check(ClairveilEvmPrivacyCallDecoder.decode(embeddedRaw.copyOfRange(2, embeddedRaw.size)) is ClairveilEvmPrivacyCall.Deposit)
        val body = """
            {
              "tx_responses": [
                {
                  "height": "21",
                  "txhash": "ABCDEF",
                  "code": 0,
                  "tx": {
                    "body": {
                      "messages": [
                        {
                          "@type": "/cosmos.evm.vm.v1.MsgEthereumTx",
                          "raw": "0x${Hex.encode(embeddedRaw)}"
                        }
                      ]
                    }
                  },
                  "events": [
                    {
                      "type": "ethereum_tx",
                      "attributes": [
                        { "key": "ethereumTxHash", "value": "0xethhash", "index": true }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(body))
        server.start()
        try {
            val rpc = RecordingRpc(
                latestBlock = 25,
                logs = emptyList(),
                txInputs = emptyMap()
            )
            val client = ClairveilEvmClient.create(
                config = ClairveilEvmConfig(
                    rpcUrl = "https://rpc.example",
                    restEndpoint = server.url("/").toString(),
                    chainId = "test-chain",
                    accountPrefix = "test",
                    shieldedAddressPrefix = "clairs",
                    denom = "utest",
                    displayExponent = 6,
                    deploymentBlock = 10,
                    scanBlockRange = 5,
                    requirePrivacyDeploymentSignal = false
                ),
                rpc = rpc,
                signer = NoopSigner,
                api = ThrowingCosmosApi
            )

            val page = client.scanEvents(ScanCursor(chainId = "test-chain", heightOrBlock = 10, limit = 50))

            assertEquals(1, rpc.logRequests.size)
            assertEquals(1, page.events.size)
            assertEquals(26L, page.nextCursor?.heightOrBlock)
            assertTrue(server.takeRequest().requestUrl?.query.orEmpty().contains("ethereum_tx.recipient"))

            val event = page.events.single() as NormalizedPrivacyEvent.Deposit
            assertEquals(21L, event.heightOrBlock)
            assertEquals("0xethhash", event.txHash)
            assertEquals(commitment, event.commitment)
            assertArrayEquals(encryptedNote.nonce, event.encryptedNote.nonce)
            assertArrayEquals(encryptedNote.ciphertext, event.encryptedNote.ciphertext)
        } finally {
            server.shutdown()
        }
    }

    private class RecordingRpc(
        private val latestBlock: Long,
        private val logs: List<EvmLogEntry>,
        private val txInputs: Map<String, ByteArray>
    ) : EvmRpcClient {
        val logRequests = mutableListOf<EvmLogRequest>()

        override suspend fun call(to: String, data: ByteArray, blockTag: String): ByteArray = ByteArray(0)

        override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = TxResult(txHash = "0xsent")

        override suspend fun getBlockNumber(): Long = latestBlock

        override suspend fun getLogs(request: EvmLogRequest): List<EvmLogEntry> {
            logRequests += request
            return logs
        }

        override suspend fun getTransactionInput(txHash: String): ByteArray? = txInputs[txHash]
    }

    private object NoopSigner : EvmSigner {
        override suspend fun address(): String = "0x1000000000000000000000000000000000000101"

        override suspend fun signTransaction(call: EvmCall): ByteArray = error("unused")

        override suspend fun signRootMessage(message: ByteArray): ByteArray = error("unused")
    }

    private object ThrowingCosmosApi : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport = error("unused")

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage = error("unused")

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = error("unused")

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = error("unused")

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = error("unused")

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("unused")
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

    private fun encodeStringAndBytes(value: String, bytes: ByteArray): ByteArray {
        val stringBytes = value.encodeToByteArray()
        val first = dynamicBytes(stringBytes)
        val second = dynamicBytes(bytes)
        return word(EvmAbi.WORD_SIZE * 2) + word(EvmAbi.WORD_SIZE * 2 + first.size) + first + second
    }

    private fun dynamicBytes(bytes: ByteArray): ByteArray = word(bytes.size) + rightPad(bytes)

    private fun word(value: Int): ByteArray {
        val raw = BigInteger.valueOf(value.toLong()).toByteArray().dropLeadingSignByte()
        return ByteArray(EvmAbi.WORD_SIZE - raw.size) + raw
    }

    private fun rightPad(bytes: ByteArray): ByteArray {
        val padding = ((bytes.size + EvmAbi.WORD_SIZE - 1) / EvmAbi.WORD_SIZE) * EvmAbi.WORD_SIZE - bytes.size
        return bytes + ByteArray(padding)
    }

    private fun ByteArray.dropLeadingSignByte(): ByteArray =
        if (size > 1 && first() == 0.toByte()) copyOfRange(1, size) else this

    private fun bytes32(seed: Int): Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE) { (seed + it).toByte() })

    private fun encryptedNote(seed: Int): EncryptedNote = EncryptedNote(
        version = ClairveilProtocol.NOTE_VERSION,
        recipientKey = bytes32(seed),
        keySalt = bytes32(seed + 1),
        nonce = ByteArray(EncryptedNote.NONCE_SIZE) { (seed + 2 + it).toByte() },
        ciphertext = ByteArray(32) { (seed + 3 + it).toByte() }
    )
}
