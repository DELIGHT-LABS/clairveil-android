package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.AuditConfig
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilNote
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.CommitmentPathAtRoot
import io.clairveil.core.CommitmentPathsAtRoot
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.EncryptedNote
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.NullifierStatus
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.ScanCursor
import io.clairveil.core.ShieldedAddressCodec
import io.clairveil.core.TransferInput
import io.clairveil.core.TransferOutput
import io.clairveil.core.TransferPayload
import io.clairveil.core.TreeState
import io.clairveil.core.TxResult
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.CosmosAccountInfo
import io.clairveil.cosmos.CosmosChainReport
import io.clairveil.cosmos.CosmosEventPage
import io.clairveil.cosmos.CosmosScanCursor
import io.clairveil.cosmos.CosmosTxResult
import io.clairveil.prover.BatchTransferProverRequest
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.DepositProof
import io.clairveil.prover.DepositProverRequest
import io.clairveil.prover.TransferProof
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.WithdrawProof
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.StoredNote
import io.clairveil.testing.canonicalDepositProofBytes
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
                encryptedNote = encryptedNote,
                proofBytes = byteArrayOf(0x01)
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
                        ByteArray(12) + Hex.decode(caller),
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
                encryptedNote = encryptedNote,
                proofBytes = byteArrayOf(0x01)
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

    @Test
    fun scanEventsRecoversDirectBatchTransferItemByIndex() = runSuspend {
        val batchId = bytes32(0x11)
        val payload = transferPayload()
        val call = ClairveilEvmPrecompileAbiAdapter().encodeDirectBatchTransfer(
            batchId = batchId,
            requests = listOf(EvmBatchTransferRequest(payload, byteArrayOf(0x01)))
        )
        val txHash = "0xbatch"
        val caller = "0x1000000000000000000000000000000000000101"
        val eventData = word(0) + bytes32(0x77).toByteArray() + word(EvmAbi.WORD_SIZE * 3) +
            dynamicBytes(payload.root.toByteArray())
        val rpc = RecordingRpc(
            latestBlock = 20,
            logs = listOf(
                EvmLogEntry(
                    address = ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS,
                    topics = listOf(
                        ClairveilEvmPrecompileAbi.batchTransferItemEventTopic,
                        ByteArray(12) + Hex.decode(caller),
                        ByteArray(12) + Hex.decode(caller),
                        batchId.toByteArray()
                    ),
                    data = eventData,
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
                requirePrivacyDeploymentSignal = false
            ),
            rpc = rpc,
            signer = NoopSigner,
            api = ThrowingCosmosApi
        )

        val page = client.scanEvents(ScanCursor(chainId = "test-chain"))

        val event = page.events.single() as NormalizedPrivacyEvent.ShieldedTransfer
        assertEquals(payload.inputs.map { it.nullifier }, event.nullifiers)
        assertEquals(payload.outputs.map { it.commitment }, event.commitments)
        assertEquals(txHash, event.txHash)
    }

    @Test
    fun batchTransferSubmitsSingleProofAndAdvancesReservationLifecycle() = runSuspend {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { (it + 1).toByte() }),
            addressPrefix = "clairs"
        )
        val note = core.createNote(AssetId("utest"), BaseUnits.of(11), material.shieldedAddress)
        val commitment = core.noteCommitment(note)
        val nullifier = core.nullifier(note, material)
        val api = BatchCosmosApi(material, commitment)
        val noteStore = InMemoryClairveilNoteStore()
        noteStore.upsert(
            listOf(
                StoredNote(
                    chainId = "test-chain",
                    commitment = commitment,
                    note = note,
                    state = NoteSpendState.VERIFIED_UNSPENT,
                    merklePath = api.path,
                    nullifier = nullifier
                )
            )
        )
        val reservationStore = InMemoryClairveilNoteReservationStore()
        val reservationManager = ClairveilNoteReservationManager(
            ownerKeyId = "wallet-test",
            nullifierLookupIndexKey = ByteArray(32) { 7 },
            store = reservationStore
        )
        val signer = RecordingBatchSigner()
        val client = ClairveilEvmClient.create(
            config = ClairveilEvmConfig(
                rpcUrl = "https://rpc.example",
                restEndpoint = "https://rest.example",
                chainId = "test-chain",
                accountPrefix = "test",
                shieldedAddressPrefix = "clairs",
                denom = "utest",
                displayExponent = 6,
                requirePrivacyDeploymentSignal = false,
                requirePrivacyReceiptVerification = false
            ),
            rpc = RecordingRpc(latestBlock = 1, logs = emptyList(), txInputs = emptyMap()),
            signer = signer,
            api = api,
            prover = BatchProver,
            noteStore = noteStore,
            reservationManager = reservationManager
        )

        val tx = client.batchTransfer(
            material = material,
            payments = listOf(
                BatchTransferPayment(material.shieldedAddress, AssetId("utest"), BaseUnits.of(7))
            ),
            expiresAtUnix = 2_000_000_000L
        )

        assertEquals("0xsent", tx.txHash)
        assertTrue(ClairveilEvmPrivacyCallDecoder.decode(signer.lastCall!!.data) is ClairveilEvmPrivacyCall.SingleProofBatchTransfer)
        val reservation = reservationStore.listReservations().single()
        assertEquals(NoteReservationStatus.SUBMITTED, reservation.status)
        assertEquals(1, reservation.broadcastAttemptCount)
        assertEquals("0xsent", reservation.submittedTxHash)
        assertTrue(reservation.payloadHash.isNotBlank())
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

    private class RecordingBatchSigner : EvmSigner {
        var lastCall: EvmCall? = null

        override suspend fun address(): String = "0x1000000000000000000000000000000000000101"

        override suspend fun signTransaction(call: EvmCall): ByteArray {
            lastCall = call
            return byteArrayOf(1, 2, 3)
        }

        override suspend fun signRootMessage(message: ByteArray): ByteArray = error("unused")
    }

    private class BatchCosmosApi(
        material: PrivacyMaterial,
        private val commitment: Bytes32
    ) : ClairveilCosmosApi {
        private val root = bytes32(0x15)
        val path: MerklePath = MerklePath(
            root = root,
            siblings = List(32) { Bytes32.from(ByteArray(Bytes32.SIZE)) },
            leafIndex = 0,
            pathHelper = List(32) { 0 }
        )
        private val auditKeyHex = material.viewPublicKey
            ?.let {
                io.clairveil.core.GoClairveilCompat.encodePointHex(
                    io.clairveil.core.EdwardsPoint(it.x, it.y)
                )
            }
            ?: error("missing view public key")

        override suspend fun getChainReport(): CosmosChainReport = CosmosChainReport(
            chainId = "test-chain",
            treeState = TreeState(root = root, height = 10, size = 1),
            auditConfigJson = null,
            disclosureConfigJson = null,
            circuitConfigJson = null,
            nodeInfoJson = null
        )

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage = error("unused")

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = false

        override suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> =
            nullifiers.map(NullifierStatus::verifiedUnspent)

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = path

        override suspend fun getAuditConfig(): AuditConfig = AuditConfig(auditKeyHex, "audit-test", 1)

        override suspend fun getCommitmentPathsAtRoot(
            commitments: List<Bytes32>,
            root: Bytes32,
            snapshotHeight: Long
        ): CommitmentPathsAtRoot {
            require(commitments == listOf(commitment))
            return CommitmentPathsAtRoot(
                root = root,
                snapshotHeight = snapshotHeight,
                leafCount = 1,
                paths = listOf(
                    CommitmentPathAtRoot(commitment, path.leafIndex, path.siblings, path.pathHelper)
                )
            )
        }

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = error("unused")

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("unused")

        private fun bytes32(seed: Int): Bytes32 =
            Bytes32.from(ByteArray(Bytes32.SIZE) { (seed + it).toByte() })
    }

    private object BatchProver : ClairveilProverClient {
        override suspend fun proveDeposit(request: DepositProverRequest): DepositProof = error("unused")

        override suspend fun proveTransfer(request: TransferProverRequest): TransferProof = error("unused")

        override suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof = error("unused")

        override suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof =
            PreparedBatchTransferProof(
                requestPayloadHash = request.payload.payloadHash,
                proofBytes = canonicalDepositProofBytes()
            )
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

    private fun transferPayload(): TransferPayload = TransferPayload(
        root = bytes32(0x21),
        assetId = AssetId("utest"),
        inputs = listOf(
            TransferInput(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(7),
                commitment = bytes32(0x31),
                nullifier = bytes32(0x41),
                merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 0)
            ),
            TransferInput(
                assetId = AssetId("utest"),
                amount = BaseUnits.of(3),
                commitment = bytes32(0x32),
                nullifier = bytes32(0x42),
                merklePath = MerklePath(root = bytes32(0x21), siblings = emptyList(), leafIndex = 1)
            )
        ),
        outputs = listOf(
            TransferOutput(note(7), bytes32(0x51), encryptedNote(0x61), viewTag = byteArrayOf(1, 2)),
            TransferOutput(note(3), bytes32(0x52), encryptedNote(0x62), viewTag = byteArrayOf(3, 4))
        )
    )

    private fun note(amount: Long): ClairveilNote = ClairveilNote(
        assetId = AssetId("utest"),
        amount = BaseUnits.of(amount),
        recipient = ShieldedAddressCodec.encode(
            prefix = "clairs",
            encryptionPublicKey = bytes32(0x71),
            spendTag = ByteArray(16) { (0x21 + it).toByte() },
            viewTag = ByteArray(16) { (0x31 + it).toByte() }
        ),
        rho = bytes32(0x81),
        blinding = bytes32(0x91)
    )

    private fun encryptedNote(seed: Int): EncryptedNote = EncryptedNote(
        version = ClairveilProtocol.NOTE_VERSION,
        recipientKey = bytes32(seed),
        keySalt = bytes32(seed + 1),
        nonce = ByteArray(EncryptedNote.NONCE_SIZE) { (seed + 2 + it).toByte() },
        ciphertext = ByteArray(32) { (seed + 3 + it).toByte() }
    )
}
