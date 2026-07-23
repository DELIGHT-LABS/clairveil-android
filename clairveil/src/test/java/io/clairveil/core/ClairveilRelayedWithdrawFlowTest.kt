package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilRelayedWithdrawFlowTest {
    @Test
    fun prepareAndSubmitUsesSeparateUserAndRelayerGateways() = runSuspend {
        val payload = samplePreparedWithdrawPayload()
        val userGateway = FakeRelayedWithdrawGateway(preparedPayload = payload)
        val relayerGateway = FakeRelayedWithdrawGateway()
        val material = ClairveilCore().derivePrivacyMaterial(
            rootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { 7 }),
            addressPrefix = "clairs"
        )
        val request = RelayedWithdrawPrepareRequest(
            amount = BaseUnits.of(10),
            transparentRecipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            material = material,
            expiresAtUnix = 4_102_448_400L
        )

        val result = ClairveilRelayedWithdrawFlow(userGateway, relayerGateway).prepareAndSubmit(
            request = request,
            chainNowUnix = 1_000L
        )

        assertSame(payload, result.preparedPayload)
        assertEquals("relayed-tx", result.tx.txHash)
        assertEquals(request.amount, userGateway.preparedAmount)
        assertEquals(request.transparentRecipient, userGateway.preparedRecipient)
        assertSame(request.material, userGateway.preparedMaterial)
        assertEquals(request.expiresAtUnix, userGateway.preparedExpiresAtUnix)
        assertSame(payload, relayerGateway.submittedPayload)
        assertEquals(1_000L, relayerGateway.submittedChainNowUnix)
    }

    private class FakeRelayedWithdrawGateway(
        private val preparedPayload: PreparedWithdrawPayload? = null
    ) : ClairveilRelayedWithdrawGateway {
        var preparedAmount: BaseUnits? = null
            private set
        var preparedRecipient: String? = null
            private set
        var preparedMaterial: PrivacyMaterial? = null
            private set
        var preparedExpiresAtUnix: Long? = null
            private set
        var submittedPayload: PreparedWithdrawPayload? = null
            private set
        var submittedChainNowUnix: Long? = null
            private set

        override suspend fun prepareWithdrawForRelay(
            amount: BaseUnits,
            transparentRecipient: String,
            material: PrivacyMaterial,
            expiresAtUnix: Long
        ): PreparedWithdrawPayload {
            preparedAmount = amount
            preparedRecipient = transparentRecipient
            preparedMaterial = material
            preparedExpiresAtUnix = expiresAtUnix
            return preparedPayload ?: error("No prepared payload configured")
        }

        override suspend fun submitPreparedWithdraw(request: PreparedWithdrawSubmitRequest): TxResult {
            submittedPayload = request.payload
            submittedChainNowUnix = request.chainNowUnix
            return TxResult(txHash = "relayed-tx")
        }

        override suspend fun getConfig(): ClairveilChainConfig = unused()

        override suspend fun getTreeState(): TreeState = unused()

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = unused()

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = unused()

        override suspend fun scanEvents(cursor: ScanCursor): ScanPage = unused()

        override suspend fun submitDeposit(request: DepositSubmitRequest): TxResult = unused()

        override suspend fun submitTransfer(request: TransferSubmitRequest): TxResult = unused()

        override suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult = unused()

        private fun unused(): Nothing = error("unused")
    }

    private fun samplePreparedWithdrawPayload(): PreparedWithdrawPayload =
        PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = "000000000000000000000000000000000000000000000000000000000000038d",
            nullifierHex = "0d2d3f51155ccf6e297e19c7d0ec2cb730a8b4613ba80182776ff94c6dd94213",
            amount = "10uclair",
            recipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )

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
