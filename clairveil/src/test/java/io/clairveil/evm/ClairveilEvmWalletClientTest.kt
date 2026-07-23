package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilNoteCodec
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.EdwardsPoint
import io.clairveil.core.GoClairveilCompat
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.NullifierStatus
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PreparedBatchTransferProof
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TxResult
import io.clairveil.core.UserDisclosureMode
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
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilEvmWalletClientTest {
    @Test
    fun defaultTransparentBalanceReaderPrefersEvmRpcBalance() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val rpcBalance = BigInteger.valueOf(7)
        val reader = DefaultClairveilEvmTransparentBalanceReader(
            config = evmConfig(restEndpoint = "https://unused-bank.example"),
            rpc = RecordingRpc(balanceWei = rpcBalance)
        )

        val balance = reader.read(account)

        assertEquals(rpcBalance, balance.amount)
        assertEquals(ClairveilEvmTransparentBalanceSource.EVM_RPC, balance.source)
    }

    @Test
    fun defaultTransparentBalanceReaderFallsBackToBankForDisplayOnly() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"balance":{"denom":"utest","amount":"42"}}""")
        )
        server.start()
        try {
            val core = ClairveilCore()
            val account = account(core)
            val reader = DefaultClairveilEvmTransparentBalanceReader(
                config = evmConfig(restEndpoint = server.url("/").toString()),
                rpc = RecordingRpc(
                    balanceWei = BigInteger.ZERO,
                    balanceError = IllegalStateException("rpc offline")
                )
            )

            val display = reader.read(account)
            val spendable = reader.readEvmSpendable(account)

            assertEquals(BigInteger.valueOf(42), display.amount)
            assertEquals(ClairveilEvmTransparentBalanceSource.COSMOS_BANK, display.source)
            assertEquals(null, spendable.amount)
            assertEquals(ClairveilEvmTransparentBalanceSource.UNAVAILABLE, spendable.source)
            assertTrue(spendable.error.orEmpty().contains("rpc offline"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun parseNativeDisplayAmountKeepsExpectedBaseUnits() {
        val amount = ClairveilEvmAmounts.parse(
            value = "6.999999999995",
            denom = "aokrw",
            decimals = 18,
            symbol = "tOKRW"
        )

        assertEquals(BigInteger("6999999999995000000"), amount.value)
    }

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
    fun refreshBalanceCountsDecodedFieldOnlyNotesForConfiguredDenom() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val client = client(balanceWei = BigInteger.valueOf(1_000))
        val note = core.createNote(
            assetId = AssetId("utest"),
            amount = BaseUnits.of(25),
            recipient = account.material.shieldedAddress
        )
        val decoded = ClairveilNoteCodec.decode(ClairveilNoteCodec.encode(note))
        val recovered = ClairveilEvmRecoveredNote(
            note = decoded,
            commitment = core.noteCommitment(decoded),
            nullifier = core.nullifier(decoded, account.material),
            txHash = "0xscan",
            heightOrBlock = 12,
            isSpent = false
        )

        val balance = client.refreshBalance(account, scannedNotes = listOf(recovered))

        assertEquals(BigInteger.valueOf(25), balance.shieldedBaseUnits.value)
        assertEquals(AssetId("utest"), balance.shieldedSpendableNotes.single().note.assetId)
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
        assertEquals(null, signer.lastCall!!.gasLimit)
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositSelector, signer.lastCall!!.data.copyOfRange(0, 4))
    }

    @Test
    fun depositBuildsProofWhenFutureDepositAbiIsEnabled() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val rpc = RecordingRpc(balanceWei = BigInteger.valueOf(100))
        val signer = RecordingSigner()
        val prover = RecordingProver()
        val client = client(
            rpc = rpc,
            signer = signer,
            prover = prover,
            requireDepositProof = true,
            depositProofAbiEnabled = true
        )

        client.deposit(
            account = account,
            amount = BaseUnits.of(9),
            memo = "sdk deposit"
        )

        val call = ClairveilEvmPrivacyCallDecoder.decode(signer.lastCall!!.data) as ClairveilEvmPrivacyCall.Deposit
        assertTrue(prover.lastDepositRequest != null)
        assertArrayEquals(ClairveilEvmPrecompileAbi.depositWithProofSelector, signer.lastCall!!.data.copyOfRange(0, 4))
        assertArrayEquals(byteArrayOf(1, 2, 3), call.proofBytes)
    }

    @Test
    fun depositRejectsProofRequirementWhileLegacyDepositAbiIsConfigured() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val signer = RecordingSigner()
        val client = client(
            rpc = RecordingRpc(balanceWei = BigInteger.valueOf(100)),
            signer = signer,
            requireDepositProof = true,
            depositProofAbiEnabled = false
        )

        try {
            client.deposit(
                account = account,
                amount = BaseUnits.of(9),
                memo = "sdk deposit"
            )
            fail("deposit should reject proof-required flow until the EVM deposit ABI is upgraded")
        } catch (error: ClairveilException) {
            assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
            assertTrue(error.message.orEmpty().contains("deposit ABI"))
        }

        assertEquals(null, signer.lastCall)
    }

    @Test
    fun depositRequiresTransparentBalanceForAmountAndReserve() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val signer = RecordingSigner()
        val client = client(
            rpc = RecordingRpc(balanceWei = BigInteger.valueOf(100)),
            signer = signer
        )

        try {
            client.deposit(
                account = account,
                amount = BaseUnits.of(98),
                memo = "sdk deposit",
                transparentBalanceReserve = BaseUnits.of(3)
            )
            fail("deposit should reserve transparent gas balance before signing")
        } catch (error: ClairveilException) {
            assertEquals(ClairveilErrorCode.INVALID_AMOUNT, error.code)
            assertTrue(error.message.orEmpty().contains("required=101utest"))
        }

        assertEquals(null, signer.lastCall)
    }

    @Test
    fun depositRequiresEvmRpcBalanceEvenWhenBankBalanceExists() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"balance":{"denom":"utest","amount":"1000"}}""")
        )
        server.start()
        try {
            val core = ClairveilCore()
            val account = account(core)
            val signer = RecordingSigner()
            val client = client(
                rpc = RecordingRpc(
                    balanceWei = BigInteger.ZERO,
                    balanceError = IllegalStateException("rpc offline")
                ),
                signer = signer,
                restEndpoint = server.url("/").toString()
            )

            try {
                client.deposit(
                    account = account,
                    amount = BaseUnits.of(9),
                    memo = "sdk deposit"
                )
                fail("deposit should require EVM RPC balance before signing")
            } catch (error: ClairveilException) {
                assertEquals(ClairveilErrorCode.NETWORK_ERROR, error.code)
                assertTrue(error.message.orEmpty().contains("EVM transparent native balance"))
            }

            assertEquals(null, signer.lastCall)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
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
    fun refreshBalancePrefersEvmRpcBalanceOverBankBalance() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"balance":{"denom":"utest","amount":"42"}}""")
        )
        server.start()
        try {
            val core = ClairveilCore()
            val account = account(core)
            val client = client(
                balanceWei = BigInteger.valueOf(1_000),
                restEndpoint = server.url("/").toString()
            )

            val balance = client.refreshBalance(account, scannedNotes = emptyList())

            assertEquals(BigInteger.valueOf(1_000), balance.transparentWei)
            assertEquals(ClairveilEvmTransparentBalanceSource.EVM_RPC, balance.transparentSource)
        } finally {
            server.shutdown()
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

    @Test
    fun sessionMergeDoesNotUnspendRediscoveredNotes() {
        val core = ClairveilCore()
        val account = account(core)
        val spent = recovered(core, account, amount = 11, txHash = "0xold", height = 1).copy(isSpent = true)
        val rediscovered = spent.copy(isSpent = false, txHash = "0xscan", heightOrBlock = 2)
        val scan = ClairveilEvmScanResult(
            eventCount = 1,
            notes = listOf(rediscovered),
            spentNullifiers = emptySet(),
            pagesScanned = 1,
            nextBlock = null,
            hasMore = false
        )

        val session = ClairveilEvmSession(account, listOf(spent)).withScanResult(scan)

        assertTrue(session.recoveredNotes.single { it.commitment == spent.commitment }.isSpent)
    }

    @Test
    fun scanNotesMarksRecoveredNoteSpentFromNullifierEndpoint() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val note = core.createNote(
            assetId = AssetId("utest"),
            amount = BaseUnits.of(13),
            recipient = account.material.shieldedAddress
        )
        val commitment = core.noteCommitment(note)
        val nullifier = core.nullifier(note, account.material)
        val client = client(
            rpc = RecordingRpc(balanceWei = BigInteger.TEN, latestBlock = 10),
            api = EventCosmosApi(
                events = listOf(
                    NormalizedPrivacyEvent.Deposit(
                        heightOrBlock = 7,
                        txHash = "0xdeposit",
                        commitment = commitment,
                        encryptedNote = core.encryptNote(note)
                    )
                ),
                usedNullifiers = setOf(nullifier)
            )
        )

        val scan = client.scanNotes(
            account = account,
            request = ClairveilEvmScanRequest(fromBlock = 0, blockLimit = 100, maxPages = 1)
        )

        assertEquals(1, scan.notes.size)
        assertTrue(scan.notes.single().isSpent)
        assertEquals(setOf(nullifier), scan.spentNullifiers)
    }

    @Test
    fun scanNotesTreatsUnavailableNullifierStatusAsUnverified() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val note = core.createNote(
            assetId = AssetId("utest"),
            amount = BaseUnits.of(13),
            recipient = account.material.shieldedAddress
        )
        val commitment = core.noteCommitment(note)
        val client = client(
            rpc = RecordingRpc(balanceWei = BigInteger.TEN, latestBlock = 10),
            api = EventCosmosApi(
                events = listOf(
                    NormalizedPrivacyEvent.Deposit(
                        heightOrBlock = 7,
                        txHash = "0xdeposit",
                        commitment = commitment,
                        encryptedNote = core.encryptNote(note)
                    )
                ),
                failNullifierQueries = true
            )
        )

        val scan = client.scanNotes(
            account = account,
            request = ClairveilEvmScanRequest(fromBlock = 0, blockLimit = 100, maxPages = 1)
        )

        assertEquals(1, scan.notes.size)
        assertFalse(scan.notes.single().isSpent)
        assertEquals(NullifierUsage.UNKNOWN, scan.notes.single().nullifierStatus)
        assertFalse(scan.notes.single().spendable())
        assertEquals(emptySet<Bytes32>(), scan.spentNullifiers)
    }

    @Test
    fun withdrawCanUseReferencePrefixForProverWhileSubmittingChainRecipient() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val note = recovered(core, account, amount = 13, txHash = "0xnote", height = 3)
        val signer = RecordingSigner()
        val prover = RecordingProver()
        val recipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
            "0x1000000000000000000000000000000000000202",
            "test"
        )
        val client = client(
            signer = signer,
            api = PathCosmosApi(),
            prover = prover,
            accountPrefix = "test",
            withdrawProverAccountPrefix = "clair"
        )

        val result = client.withdraw(
            account = account,
            transparentRecipient = recipient,
            amount = BaseUnits.of(13),
            scannedNotes = listOf(note),
            expiresAtUnix = 1_900_000_000L,
            autoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = false)
        )

        assertTrue(prover.lastWithdrawRequest!!.payload.transparentRecipient.startsWith("clair1"))
        assertEquals(recipient, result.payload.transparentRecipient)
        assertArrayEquals(result.payload.recipientBytes, prover.lastWithdrawRequest!!.payload.recipientBytes)
        assertEquals(Bytes32.SIZE, result.payload.newNoteCommitment.size)
        assertEquals(Bytes32.SIZE, result.payload.encryptedNote.size)
        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, signer.lastCall!!.data.copyOfRange(0, 4))
    }

    @Test
    fun prepareRelayWithdrawBuildsPayloadWithoutSubmittingTransaction() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val note = recovered(core, account, amount = 13, txHash = "0xnote", height = 3)
        val signer = RecordingSigner()
        val prover = RecordingProver()
        val recipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
            "0x1000000000000000000000000000000000000202",
            "test"
        )
        val client = client(
            signer = signer,
            api = PathCosmosApi(),
            prover = prover,
            accountPrefix = "test",
            withdrawProverAccountPrefix = "clair"
        )

        val result = client.prepareWithdrawForRelay(
            account = account,
            transparentRecipient = recipient,
            amount = BaseUnits.of(13),
            scannedNotes = listOf(note),
            expiresAtUnix = 1_900_000_000L,
            autoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = false)
        )

        assertEquals("13utest", result.preparedPayload.amount)
        assertEquals(recipient, result.preparedPayload.recipient)
        assertEquals("test-chain", result.preparedPayload.chainId)
        assertEquals(note.commitment, result.commitment)
        assertTrue(result.preparedPayload.payloadHash.isNotBlank())
        assertTrue(prover.lastWithdrawRequest!!.payload.transparentRecipient.startsWith("clair1"))
        assertEquals(null, signer.lastCall)
    }

    @Test
    fun relayWithdrawAutoPlanUsesUserSignerForPreparationTransfer() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val firstNote = recovered(core, account, amount = 7, txHash = "0xnote1", height = 3)
        val secondNote = recovered(core, account, amount = 6, txHash = "0xnote2", height = 4)
        val userSigner = RecordingSigner(address = "0x1000000000000000000000000000000000000101")
        val api = PathCosmosApi(auditConfigJson = account.auditConfigJson())
        val prover = RecordingProver()
        val userClient = client(signer = userSigner, api = api, prover = prover)

        runCatching {
            userClient.prepareWithdrawForRelay(
                account = account,
                transparentRecipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                    "0x1000000000000000000000000000000000000202",
                    "test"
                ),
                amount = BaseUnits.of(13),
                scannedNotes = listOf(firstNote, secondNote),
                expiresAtUnix = 1_900_000_000L,
                autoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = true, autoDummy = false, autoSign = true, maxSteps = 1)
            )
        }

        assertArrayEquals(ClairveilEvmPrecompileAbi.transferSelector, userSigner.lastCall!!.data.copyOfRange(0, 4))
        val preparationTransfer =
            ClairveilEvmPrivacyCallDecoder.decode(userSigner.lastCall!!.data) as ClairveilEvmPrivacyCall.Transfer
        assertEquals(TransferDisclosurePolicy.ALL_PRIVATE.wireValue, preparationTransfer.userPrivacyPolicy)
        assertEquals(UserDisclosureMode.NONE.wireValue, preparationTransfer.userDisclosureMode)
        assertEquals(null, preparationTransfer.preparedUserDisclosure.digest)
        assertTrue(preparationTransfer.preparedUserDisclosure.payload.isEmpty())
    }

    @Test
    fun relayWithdrawPlanStepUsesUserSignerForOnePreparationTransfer() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val firstNote = recovered(core, account, amount = 7, txHash = "0xnote1", height = 3)
        val secondNote = recovered(core, account, amount = 6, txHash = "0xnote2", height = 4)
        val userSigner = RecordingSigner(address = "0x1000000000000000000000000000000000000101")
        val api = PathCosmosApi(auditConfigJson = account.auditConfigJson())
        val prover = RecordingProver()
        val userClient = client(signer = userSigner, api = api, prover = prover)

        val progress = userClient.executeRelayWithdrawPlanStep(
            account = account,
            transparentRecipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                "0x1000000000000000000000000000000000000202",
                "test"
            ),
            amount = BaseUnits.of(13),
            scannedNotes = listOf(firstNote, secondNote),
            expiresAtUnix = 1_900_000_000L,
            autoPlanOptions = ClairveilEvmAutoPlanOptions(
                enabled = true,
                autoDummy = false,
                autoSign = false,
                scanRequest = ClairveilEvmScanRequest(fromBlock = 2, blockLimit = 100, maxPages = 1)
            )
        )

        assertArrayEquals(ClairveilEvmPrecompileAbi.transferSelector, userSigner.lastCall!!.data.copyOfRange(0, 4))
        assertEquals(ClairveilEvmAutoPlanAction.FINAL_TRANSFER, progress.action)
        assertEquals(false, progress.isFinal)
        assertEquals(true, progress.requiresRescan)
    }

    @Test
    fun relayerSubmitPreparedWithdrawSignsPrecompileCall() = runSuspend {
        val signer = RecordingSigner()
        val client = client(signer = signer)
        val prepared = PreparedWithdrawPayload(
            proofHex = "010203",
            rootHex = hex32(0x22),
            nullifierHex = hex32(0x32),
            amount = "13utest",
            recipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                "0x1000000000000000000000000000000000000202",
                "test"
            ),
            chainId = "test-chain",
            expiresAtUnix = 1_900_000_000L
        )

        val tx = client.submitPreparedWithdrawAsRelayer(prepared, chainNowUnix = 1_800_000_000L)

        assertEquals("0xsent", tx.txHash)
        assertArrayEquals(ClairveilEvmPrecompileAbi.withdrawSelector, signer.lastCall!!.data.copyOfRange(0, 4))
        val tupleBase = EvmAbi.functionTupleBase(signer.lastCall!!.data, ClairveilEvmPrecompileAbi.withdrawSelector)
        assertArrayEquals(Bytes32.fromHex(prepared.rootHex).toByteArray(), EvmAbi.bytesComponent(signer.lastCall!!.data, tupleBase, 1))
        assertArrayEquals(Bytes32.fromHex(prepared.nullifierHex).toByteArray(), EvmAbi.bytesComponent(signer.lastCall!!.data, tupleBase, 2))
        assertEquals("13utest", EvmAbi.stringComponent(signer.lastCall!!.data, tupleBase, 5))
        assertEquals("test-chain", EvmAbi.stringComponent(signer.lastCall!!.data, tupleBase, 7))
        assertEquals(BigInteger.valueOf(1_900_000_000L), EvmAbi.uintComponent(signer.lastCall!!.data, tupleBase, 8))
    }

    @Test
    fun withdrawSkipsChainUsedNullifierBeforePlanning() = runSuspend {
        val core = ClairveilCore()
        val account = account(core)
        val usedNote = recovered(core, account, amount = 13, txHash = "0xused", height = 3)
        val freshNote = recovered(core, account, amount = 13, txHash = "0xfresh", height = 4)
        val client = client(
            api = PathCosmosApi(
                auditConfigJson = account.auditConfigJson(),
                usedNullifiers = setOf(usedNote.nullifier)
            )
        )

        val result = client.withdraw(
            account = account,
            transparentRecipient = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                "0x1000000000000000000000000000000000000202",
                "test"
            ),
            amount = BaseUnits.of(13),
            scannedNotes = listOf(usedNote, freshNote),
            expiresAtUnix = 1_900_000_000L,
            autoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = false)
        )

        assertEquals(freshNote.commitment, result.commitment)
        assertTrue(result.recoveredNotes.single { it.commitment == usedNote.commitment }.isSpent)
        assertTrue(result.recoveredNotes.single { it.commitment == freshNote.commitment }.isSpent)
    }

    @Test
    fun transferCanUseReferencePrefixForProverWhileSubmittingChainCreator() = runSuspend {
        val core = ClairveilCore()
        val account = account(
            core,
            accountAddress = ClairveilEvmAccounts.accountAddressFromEvmAddress(
                "0x1000000000000000000000000000000000000101",
                "test"
            )
        )
        val firstNote = recovered(core, account, amount = 7, txHash = "0xnote1", height = 3)
        val secondNote = recovered(core, account, amount = 6, txHash = "0xnote2", height = 4)
        val signer = RecordingSigner()
        val prover = RecordingProver()
        val client = client(
            signer = signer,
            api = PathCosmosApi(auditConfigJson = account.auditConfigJson()),
            prover = prover,
            accountPrefix = "test",
            transferProverAccountPrefix = "clair"
        )

        val result = client.transfer(
            account = account,
            recipient = account.material.shieldedAddress,
            amount = BaseUnits.of(13),
            scannedNotes = listOf(firstNote, secondNote),
            autoPlanOptions = ClairveilEvmAutoPlanOptions(enabled = false)
        )

        assertTrue(prover.lastTransferRequest!!.payload.creator.startsWith("clair1"))
        assertEquals(account.accountAddress, result.payload.creator)
        assertArrayEquals(ClairveilEvmPrecompileAbi.transferSelector, signer.lastCall!!.data.copyOfRange(0, 4))
    }

    private fun client(
        balanceWei: BigInteger = BigInteger.TEN,
        rpc: RecordingRpc = RecordingRpc(balanceWei),
        signer: EvmSigner = RecordingSigner(),
        restEndpoint: String = "https://privacy-rest.example",
        api: ClairveilCosmosApi = DeployedCosmosApi,
        prover: ClairveilProverClient = RecordingProver(),
        accountPrefix: String = "test",
        requireDepositProof: Boolean = false,
        depositProofAbiEnabled: Boolean = false,
        transferProverAccountPrefix: String? = null,
        withdrawProverAccountPrefix: String? = null
    ): ClairveilEvmWalletClient =
        ClairveilEvmWalletClient(
            config = ClairveilEvmWalletConfig(
                evm = ClairveilEvmConfig(
                    rpcUrl = "https://rpc.example",
                    restEndpoint = restEndpoint,
                    chainId = "test-chain",
                    accountPrefix = accountPrefix,
                    requireDepositProof = requireDepositProof,
                    depositProofAbiEnabled = depositProofAbiEnabled,
                    transferProverAccountPrefix = transferProverAccountPrefix,
                    withdrawProverAccountPrefix = withdrawProverAccountPrefix,
                    shieldedAddressPrefix = "clairs",
                    denom = "utest",
                    displayExponent = 6,
                    requirePrivacyReceiptVerification = false
                )
            ),
            rpc = rpc,
            signer = signer,
            api = api,
            prover = prover
        )

    private fun evmConfig(restEndpoint: String = "https://privacy-rest.example"): ClairveilEvmConfig =
        ClairveilEvmConfig(
            rpcUrl = "https://rpc.example",
            restEndpoint = restEndpoint,
            chainId = "test-chain",
            accountPrefix = "test",
            shieldedAddressPrefix = "clairs",
            denom = "utest",
            displayExponent = 6,
            requirePrivacyReceiptVerification = false
        )

    private fun account(
        core: ClairveilCore,
        accountAddress: String = "test1account"
    ): ClairveilEvmAccount {
        val material: PrivacyMaterial = core.derivePrivacyMaterial(
            rootSeed = RootSeed.fromBytes(ByteArray(32) { index -> (index + 1).toByte() }),
            addressPrefix = "clairs",
            context = accountAddress
        )
        return ClairveilEvmAccount(
            transparentAddress = "0x1000000000000000000000000000000000000101",
            transparentPublicKey = ByteArray(33) { 1 },
            accountAddress = accountAddress,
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

    private fun hex32(seed: Int): String = Hex.encode(ByteArray(Bytes32.SIZE) { (seed + it).toByte() })

    private class RecordingRpc(
        private val balanceWei: BigInteger,
        private val latestBlock: Long = 1,
        private val balanceError: RuntimeException? = null
    ) : EvmRpcClient {
        override suspend fun call(to: String, data: ByteArray, blockTag: String): ByteArray = ByteArray(0)

        override suspend fun sendRawTransaction(rawTransaction: ByteArray): TxResult = TxResult(txHash = "0xsent")

        override suspend fun getBlockNumber(): Long = latestBlock

        override suspend fun getBalanceWei(address: String, blockTag: String): BigInteger {
            balanceError?.let { throw it }
            return balanceWei
        }
    }

    private class RecordingSigner(
        private val rootSignature: ByteArray = ByteArray(64),
        private val address: String = "0x1000000000000000000000000000000000000101"
    ) : EvmSigner {
        var lastCall: EvmCall? = null
        var lastRootMessage: ByteArray? = null

        override suspend fun address(): String = address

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

    private class PathCosmosApi(
        private val auditConfigJson: String? = null,
        private val usedNullifiers: Set<Bytes32> = emptySet()
    ) : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport =
            DeployedCosmosApi.getChainReport().copy(auditConfigJson = auditConfigJson)

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage = error("unused")

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean = nullifier in usedNullifiers

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath {
            fun bytes32(value: Int): Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE) { value.toByte() })
            return MerklePath(
                root = bytes32(0x42),
                siblings = List(32) { bytes32(0) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            )
        }

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = error("unused")

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("unused")
    }

    private class EventCosmosApi(
        private val events: List<NormalizedPrivacyEvent>,
        private val usedNullifiers: Set<Bytes32> = emptySet(),
        private val failNullifierQueries: Boolean = false
    ) : ClairveilCosmosApi {
        override suspend fun getChainReport(): CosmosChainReport = DeployedCosmosApi.getChainReport()

        override suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage =
            CosmosEventPage(events = events, nextCursor = null)

        override suspend fun isNullifierUsed(nullifier: Bytes32): Boolean {
            if (failNullifierQueries) error("nullifier query unavailable")
            return nullifier in usedNullifiers
        }

        override suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus> {
            if (failNullifierQueries) error("batch nullifier query unavailable")
            return nullifiers.map { nullifier ->
                if (nullifier in usedNullifiers) {
                    NullifierStatus.spent(nullifier)
                } else {
                    NullifierStatus.verifiedUnspent(nullifier)
                }
            }
        }

        override suspend fun getMerklePath(commitment: Bytes32): MerklePath = error("unused")

        override suspend fun getAccountInfo(address: String): CosmosAccountInfo = error("unused")

        override suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult = error("unused")
    }

    private fun ClairveilEvmAccount.auditConfigJson(): String {
        val auditKey = material.viewPublicKey ?: error("missing view public key")
        val auditKeyHex = GoClairveilCompat.encodePointHex(EdwardsPoint(auditKey.x, auditKey.y))
        return """{"audit_master_pubkey_hex":"$auditKeyHex"}"""
    }

    private class RecordingProver : ClairveilProverClient {
        var lastDepositRequest: DepositProverRequest? = null
        var lastTransferRequest: TransferProverRequest? = null
        var lastWithdrawRequest: WithdrawProverRequest? = null

        override suspend fun proveDeposit(request: DepositProverRequest): DepositProof {
            lastDepositRequest = request
            return DepositProof(
                responseVersion = ClairveilProtocol.DEPOSIT_PROVER_RESPONSE_VERSION,
                proofBytes = byteArrayOf(1, 2, 3)
            )
        }

        override suspend fun proveTransfer(request: TransferProverRequest): TransferProof {
            lastTransferRequest = request
            return TransferProof(
                responseVersion = ClairveilProtocol.PROVER_RESPONSE_VERSION,
                payloadHash = request.payload.payloadHash(),
                proofBytes = byteArrayOf(1, 2, 3)
            )
        }

        override suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof {
            lastWithdrawRequest = request
            return WithdrawProof(
                responseVersion = ClairveilProtocol.PROVER_RESPONSE_VERSION,
                payloadHash = request.payload.payloadHash(),
                proofBytes = byteArrayOf(1, 2, 3)
            )
        }

        override suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof =
            error("unused")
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
