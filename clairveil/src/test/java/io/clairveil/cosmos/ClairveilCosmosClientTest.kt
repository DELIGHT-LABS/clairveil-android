package io.clairveil.cosmos

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.DepositSubmitRequest
import io.clairveil.core.MerklePath
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.RootSeed
import io.clairveil.prover.BatchTransferProverRequest
import io.clairveil.prover.ClairveilProverClient
import io.clairveil.prover.DepositProof
import io.clairveil.prover.DepositProverRequest
import io.clairveil.prover.TransferProof
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.WithdrawProof
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.testing.canonicalDepositProofBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilCosmosClientTest {
    @Test
    fun depositBuildsProofAndCarriesItIntoTheBroadcastMessage() = runSuspend {
        val txEncoder = RecordingTxEncoder()
        val prover = RecordingProver()
        val client = client(txEncoder = txEncoder, prover = prover)
        val material = client.deriveAccount(RootSeed.fromBytes(ByteArray(32) { (it + 1).toByte() }))

        val result = client.deposit(
            amount = BaseUnits.of(7),
            material = material,
            memo = "deposit"
        )

        val msg = txEncoder.lastUnsignedTx!!.messages.single() as CosmosClairveilMsg.Deposit
        assertEquals("0xtxhash", result.txHash)
        assertTrue(prover.lastDepositRequest != null)
        assertArrayEquals(canonicalDepositProofBytes(), msg.proofBytes)
    }

    @Test
    fun submitDepositRejectsProoflessRequestWhenTheChainRequiresProof() = runSuspend {
        val txEncoder = RecordingTxEncoder()
        val client = client(txEncoder = txEncoder)
        val core = ClairveilCore()
        val material = client.deriveAccount(RootSeed.fromBytes(ByteArray(32) { (it + 1).toByte() }))
        val note = core.createNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(7),
            recipient = material.shieldedAddress,
            memo = "deposit"
        )

        try {
            client.submitDeposit(
                DepositSubmitRequest(
                    assetId = note.assetId,
                    amount = note.amount,
                    commitment = core.noteCommitment(note),
                    encryptedNote = core.encryptNote(note)
                )
            )
            fail("submitDeposit should reject a proofless request when deposit proof is required")
        } catch (error: ClairveilException) {
            assertEquals(ClairveilErrorCode.INVALID_PAYLOAD, error.code)
            assertTrue(error.message.orEmpty().contains("deposit proof"))
        }

        assertEquals(null, txEncoder.lastUnsignedTx)
    }

    private fun client(
        api: ClairveilCosmosApi = RecordingApi(),
        signer: CosmosClairveilSigner = RecordingSigner(),
        prover: ClairveilProverClient = RecordingProver(),
        txEncoder: RecordingTxEncoder = RecordingTxEncoder()
    ): ClairveilCosmosClient =
        ClairveilCosmosClient(
            config = ClairveilCosmosConfig(
                restEndpoint = "https://rest.example",
                chainId = "clairveil-local-1",
                accountPrefix = "clair",
                shieldedAddressPrefix = "clairs",
                denom = "uclair",
                displayExponent = 6,
                requireDepositProof = true
            ),
            api = api,
            signer = signer,
            prover = prover,
            txEncoder = txEncoder
        )

    private class RecordingSigner : CosmosClairveilSigner {
        override suspend fun signDirect(signDocBytes: ByteArray): ByteArray = byteArrayOf(0x01)

        override suspend fun publicKey(): ByteArray = ByteArray(33) { 0x02 }

        override suspend fun address(prefix: String): String = "${prefix}1pyysjzgfpyysjzgfpyysjzgfpyysjzgf0j5ga5"
    }

    private class RecordingApi : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport = error("unused")

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage = error("unused")

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = error("unused")

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = error("unused")

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = CosmosAccountInfo(
            address = address,
            accountNumber = 7,
            sequence = 3
        )

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = CosmosTxResult(
            txHash = "0xtxhash",
            height = 12,
            code = 0
        )
    }

    private class RecordingTxEncoder : CosmosTxEncoder {
        var lastUnsignedTx: CosmosUnsignedTx? = null

        override fun buildSignRequest(
            unsignedTx: CosmosUnsignedTx,
            publicKey: ByteArray,
            chainId: String
        ): CosmosSignRequest {
            lastUnsignedTx = unsignedTx
            return CosmosSignRequest(
                signDocBytes = byteArrayOf(0x01, 0x02),
                unsignedTx = unsignedTx,
                bodyBytes = byteArrayOf(0x03),
                authInfoBytes = byteArrayOf(0x04)
            )
        }

        override fun buildSignedTx(signRequest: CosmosSignRequest, signature: ByteArray): CosmosSignedTx =
            CosmosSignedTx(txRawBytes = byteArrayOf(0x05, 0x06))
    }

    private class RecordingProver : ClairveilProverClient {
        var lastDepositRequest: DepositProverRequest? = null

        override suspend fun proveDeposit(request: DepositProverRequest): DepositProof {
            lastDepositRequest = request
            return DepositProof(
                responseVersion = "v1",
                noteCommitment = request.commitment,
                proofBytes = canonicalDepositProofBytes()
            )
        }

        override suspend fun proveTransfer(request: TransferProverRequest): TransferProof = error("unused")

        override suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof = error("unused")

        override suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof =
            error("unused")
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
