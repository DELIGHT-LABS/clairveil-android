package io.clairveil.evm

import com.sun.net.httpserver.HttpServer
import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.MerklePath
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.TxResult
import io.clairveil.cosmos.ClairveilCosmosApi
import io.clairveil.cosmos.CosmosAccountInfo
import io.clairveil.cosmos.CosmosChainReport
import io.clairveil.cosmos.CosmosEventPage
import io.clairveil.cosmos.CosmosScanCursor
import io.clairveil.cosmos.CosmosTxResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import java.net.InetSocketAddress
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilEvmWalletClientTest {
    @Test
    fun refreshBalanceOnlyUsesScanDerivedNotes() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val client = client(balanceWei = BigInteger.valueOf(1_000))
        val note = core.createNote(
            assetId = AssetId("utest"),
            amount = BaseUnits.of(25),
            recipient = account.material.shieldedAddress
        )
        val recovered = ClairveilEvmRecoveredNote(
            note = note,
            commitment = core.noteCommitment(note),
            nullifier = core.nullifier(note, account.material),
            txHash = "0xscan",
            heightOrBlock = 12,
            isSpent = false
        )

        val emptyBalance = client.refreshBalance(account, scannedNotes = emptyList())
        val scannedBalance = client.refreshBalance(account, scannedNotes = listOf(recovered))

        assertEquals(BigInteger.valueOf(1_000), emptyBalance.transparentWei)
        assertEquals(BigInteger.ZERO, emptyBalance.shieldedBaseUnits.value)
        assertEquals(BigInteger.valueOf(25), scannedBalance.shieldedBaseUnits.value)
    }

    @Test
    fun depositDoesNotCreateLocalShieldedBalance() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val rpc = RecordingRpc(balanceWei = BigInteger.valueOf(100))
        val signer = RecordingSigner()
        val client = client(rpc = rpc, signer = signer)

        val deposit = client.deposit(
            account = account,
            amount = BaseUnits.of(9),
            memo = "sdk deposit"
        )
        val balance = client.refreshBalance(account, scannedNotes = emptyList())

        assertEquals("0xsent", deposit.tx.txHash)
        assertEquals(BigInteger.ZERO, balance.shieldedBaseUnits.value)
        assertTrue(signer.lastCall?.to.equals(ClairveilEvmPrecompileAbi.PRIVACY_PRECOMPILE_ADDRESS, ignoreCase = true))
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, signer.lastCall!!.data.copyOfRange(0, 4))
    }

    @Test
    fun depositRejectsUndeployedPrivacyEndpointBeforeSigning() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val rpc = RecordingRpc(balanceWei = BigInteger.valueOf(100))
        val signer = RecordingSigner()
        val client = client(rpc = rpc, signer = signer, api = UndeployedCosmosApi)

        try {
            client.deposit(
                account = account,
                amount = BaseUnits.of(9),
                memo = "sdk deposit"
            )
            fail("deposit should reject endpoints without a privacy deployment signal")
        } catch (error: ClairveilException) {
            assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
            assertTrue(error.message.orEmpty().contains("not deployed"))
        }

        assertEquals(null, signer.lastCall)
    }

    @Test
    fun refreshBalancePrefersBankBalanceOverEvmBalance() = runSuspend {
        val server = HttpServer.create(InetSocketAddress(0), 0)
        server.createContext("/cosmos/bank/v1beta1/balances/test1account/by_denom") { exchange ->
            val body = """{"balance":{"denom":"utest","amount":"42"}}"""
            exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        try {
            val core = ClairveilCore()
            val account = account(core)
            val client = client(
                balanceWei = BigInteger.valueOf(1_000),
                restEndpoint = "http://127.0.0.1:${server.address.port}"
            )

            val balance = client.refreshBalance(account, scannedNotes = emptyList())

            assertEquals(BigInteger.valueOf(42), balance.transparentWei)
            assertEquals("cosmos_bank", balance.transparentSource)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun deriveAccountSignsSdkRootMessage() = runSuspend {
        val signer = RecordingSigner(rootSignature = ByteArray(65) { (it + 1).toByte() })
        val client = client(signer = signer)
        val publicKey = ByteArray(33) { 7 }

        val account = client.deriveAccount(publicKey)

        val expectedAddress = ClairveilEvmAccounts.accountAddressFromEvmAddress(
            "0x1000000000000000000000000000000000000101",
            "test"
        )
        assertEquals(expectedAddress, account.accountAddress)
        assertArrayEquals(
            ClairveilEvmAccounts.rootSigningMessageForEvmAddress(
                "0x1000000000000000000000000000000000000101",
                publicKey,
                "test"
            ),
            signer.lastRootMessage
        )
        assertEquals(64, account.rootSignature.size)
        assertTrue(account.material.shieldedAddress.encoded.startsWith("clairs"))
    }

    @Test
    fun sessionMergeKeepsExistingNotesAndAppliesSpentNullifiers() {
        val core = ClairveilCore()
        val account = account(core)
        val existing = recovered(core, account, amount = 11, txHash = "0xold", height = 1)
        val scanned = recovered(core, account, amount = 12, txHash = "0xnew", height = 2)
        val scan = ClairveilEvmScanResult(
            eventCount = 1,
            notes = listOf(scanned),
            spentNullifiers = setOf(existing.nullifier),
            pagesScanned = 1,
            nextBlock = null,
            hasMore = false
        )

        val session = ClairveilEvmSession(account, listOf(existing)).withScanResult(scan)

        assertEquals(2, session.recoveredNotes.size)
        assertTrue(session.recoveredNotes.first { it.commitment == existing.commitment }.isSpent)
        assertTrue(session.recoveredNotes.first { it.commitment == scanned.commitment }.spendable())
    }

    private fun client(
        balanceWei: BigInteger = BigInteger.TEN,
        rpc: RecordingRpc = RecordingRpc(balanceWei),
        signer: EvmSigner = RecordingSigner(),
        restEndpoint: String = "http://127.0.0.1:1",
        api: ClairveilCosmosApi = DeployedCosmosApi
    ): ClairveilEvmWalletClient =
        ClairveilEvmWalletClient(
            config = ClairveilEvmWalletConfig(
                evm = ClairveilEvmConfig(
                    rpcUrl = "https://rpc.example",
                    restEndpoint = restEndpoint,
                    chainId = "test-chain",
                    accountPrefix = "test",
                    shieldedAddressPrefix = "clairs",
                    denom = "utest",
                    displayExponent = 6,
                    requirePrivacyReceiptVerification = false
                )
            ),
            rpc = rpc,
            signer = signer,
            api = api
        )

    private fun account(core: ClairveilCore): ClairveilEvmAccount {
        val material: PrivacyMaterial = core.derivePrivacyMaterial(
            rootSeed = RootSeed.fromBytes(ByteArray(32) { index -> (index + 1).toByte() }),
            addressPrefix = "clairs",
            context = "test1account"
        )
        return ClairveilEvmAccount(
            transparentAddress = "0x1000000000000000000000000000000000000101",
            transparentPublicKey = ByteArray(33) { 1 },
            accountAddress = "test1account",
            rootSigningMessage = ByteArray(0),
            rootSignature = ByteArray(0),
            material = material
        )
    }

    private fun recovered(
        core: ClairveilCore,
        account: ClairveilEvmAccount,
        amount: Long,
        txHash: String,
        height: Long
    ): ClairveilEvmRecoveredNote {
        val note = core.createNote(
            assetId = AssetId("utest"),
            amount = BaseUnits.of(amount),
            recipient = account.material.shieldedAddress
        )
        return ClairveilEvmRecoveredNote(
            note = note,
            commitment = core.noteCommitment(note),
            nullifier = core.nullifier(note, account.material),
            txHash = txHash,
            heightOrBlock = height,
            isSpent = false
        )
    }

    private class RecordingRpc(
        private val balanceWei: BigInteger
    ) : EvmRpcClient {
        override suspend fun call(to: String, data: ByteArray, blockTag: String): ByteArray = ByteArray(0)

        override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = TxResult(txHash = "0xsent")

        override suspend fun getBalanceWei(address: String, blockTag: String): BigInteger = balanceWei
    }

    private class RecordingSigner(
        private val rootSignature: ByteArray = ByteArray(64)
    ) : EvmSigner {
        var lastCall: EvmCall? = null
        var lastRootMessage: ByteArray? = null

        override suspend fun address(): String = "0x1000000000000000000000000000000000000101"

        override suspend fun signTransaction(call: EvmCall): ByteArray {
            lastCall = call
            return byteArrayOf(1, 2, 3)
        }

        override suspend fun signRootMessage(message: ByteArray): ByteArray {
            lastRootMessage = message.copyOf()
            return rootSignature.copyOf()
        }
    }

    private object DeployedCosmosApi : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport = CosmosChainReport(
            chainId = "test-chain",
            treeState = null,
            auditConfigJson = null,
            disclosureConfigJson = null,
            circuitConfigJson = null,
            nodeInfoJson = """{"application_version":{"build_deps":[{"path":"github.com/DELIGHT-LABS/clairveil"}]}}"""
        )

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage = error("unused")

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = error("unused")

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = error("unused")

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = error("unused")

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("unused")
    }

    private object UndeployedCosmosApi : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport = CosmosChainReport(
            chainId = "test-chain",
            treeState = null,
            auditConfigJson = null,
            disclosureConfigJson = null,
            circuitConfigJson = null,
            nodeInfoJson = """{"application_version":{"git_commit":"0ef8f5772c61514aa3c50fdfbbd34ecec85564e1"}}"""
        )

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
}
