package io.clairveil.wallet

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.planning.TransferRecipient
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.transaction.TxResult
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.NoteReservationStatus
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import io.clairveil.support.RealWalletFixture
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ClairveilWalletTest {
    private class Harness(val f: RealWalletFixture, proving: ClairveilProving = f.proving, fundingPrincipal: ByteArray = f.prepared.intent.principal) {
        val notes = InMemoryClairveilNoteStore()
        val reservations = InMemoryClairveilNoteReservationStore()
        val events = mutableListOf<String>()
        val intents = mutableListOf<ClairveilTransactionRecord>()
        var recordIntent: suspend (ClairveilTransactionRecord) -> Unit = {}
        var sendError = false
        var broadcasts = 0
        var receiptHeight = 21L
        val storage = ClairveilStorage(notes, ClairveilReservationIndex(reservations, ByteArray(32) { 7 })) { intent ->
            recordIntent(intent)
            intents += intent
            object : PrivacySubmissionObserver {
                override suspend fun beforeBroadcast(signedTransaction: ByteArray, expectedTxHash: String) { events += "journal-attempt" }
                override suspend fun accepted(txHash: String) { events += "journal-accepted" }
            }
        }
        val submitter = ClairveilV2Submitter { _, observer ->
            observer.beforeBroadcast(byteArrayOf(7), "tx")
            broadcasts++
            if (sendError) error("ambiguous network failure")
            observer.accepted("tx")
            TxResult("tx", receiptHeight)
        }
        val wallet = ClairveilWallet(
            f.real.runtime.trust, f.api, f.material, storage, proving,
            { io.clairveil.core.encoding.Hex.decode(it) }, { fundingPrincipal }, { submitter }, { 100 }
        )
        suspend fun seed() {
            notes.bindScope(PrivacyNoteScope.auditV2(f.real.runtime.chain, "privacy", f.material.shieldedAddress.encoded, f.real.runtime.trust.networkNonce))
            notes.upsert(f.inputs.map { StoredNote(f.real.runtime.chain, it.commitment, it.note, nullifier = it.nullifier) })
        }
    }

    @Test
    fun missingFinalOrHelperCircuitsCannotCreateAZeroNoteOrReserveInputs(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val deposit = AuditFieldCircuit.DEPOSIT
            val transfer = AuditFieldCircuit.TRANSFER
            val withdraw = AuditFieldCircuit.WITHDRAW
            val manifest = Hex.decode(f.real.vectors.json.getString("manifest_hex"))
            val asset = AssetId("uclair")
            val smaller = f.inputs.single().note.amount - BaseUnits.of(1)
            val payment = TransferRecipient(f.material.shieldedAddress, asset, smaller)
            val expiry = f.prepared.intent.expiresAtUnix
            for ((missing, isWithdrawal) in listOf(withdraw to true, transfer to false, deposit to false, transfer to true)) {
                val enabled = setOf(deposit, transfer, withdraw) - missing
                val keys = enabled.associateWith { f.real.artifacts.verifyingKey(it) }
                val artifacts = AuditVerifierArtifacts.loadSelected(manifest, f.real.runtime.identity, keys, true)
                val h = Harness(f, ClairveilProving(f.proving.prover, artifacts, f.crypto))
                h.seed()
                val error = assertThrows(ClairveilException::class.java) {
                    runBlocking {
                        if (isWithdrawal) {
                            h.wallet.prepareWithdrawStep(asset, smaller, "0x" + "31".repeat(20), expiry)
                        } else {
                            h.wallet.prepareTransferStep(payment, expiry)
                        }
                    }
                }
                assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, error.code)
                assertTrue(error.message.orEmpty().contains(missing.circuitId))
                assertTrue(h.intents.isEmpty())
                assertTrue(h.reservations.listReservations().isEmpty())
                assertEquals(0, h.broadcasts)
            }
            assertEquals(0, f.noteIndex)
            assertEquals(0, f.outputIndex)
            assertEquals(0, f.witnessCalls)
            assertEquals(0, f.requests)
        }
    }

    @Test
    fun emptyOrInsufficientOrdinarySpendsFailWithInvalidAmountBeforePreparingAHelper(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f)
            val asset = AssetId("uclair")
            // A single sufficient note may need a zero-note helper; a single smaller note must not.
            val amount = f.inputs.single().note.amount + BaseUnits.of(1)
            val expiry = f.prepared.intent.expiresAtUnix
            fun invalidAmount(prepare: suspend () -> ClairveilPreparedTransaction) {
                val error = assertThrows(ClairveilException::class.java) { runBlocking { prepare() } }
                assertEquals(ClairveilErrorCode.INVALID_AMOUNT, error.code)
            }
            fun rejectBothSpends() {
                invalidAmount { h.wallet.prepareTransferStep(TransferRecipient(f.material.shieldedAddress, asset, amount), expiry) }
                invalidAmount { h.wallet.prepareWithdrawStep(asset, amount, "0x" + "31".repeat(20), expiry) }
            }
            rejectBothSpends()
            h.seed()
            rejectBothSpends()
            assertEquals(0, f.witnessCalls)
            assertEquals(0, f.requests)
            assertTrue(h.intents.isEmpty())
            assertTrue(h.reservations.listReservations().isEmpty())
            assertEquals(0, h.broadcasts)
        }
    }

    @Test
    fun publicTransferAndWithdrawalApiUseRealProofVerificationWithoutHostAssembly(): Unit = runBlocking {
        for (kind in listOf(AuditKind.TRANSFER, AuditKind.WITHDRAW)) RealWalletFixture.create(kind).use { f ->
            val h = Harness(f); h.seed()
            val amount = if (kind == AuditKind.WITHDRAW) f.inputs.single().note.amount else f.outputs[0].amount
            val operation = if (kind == AuditKind.WITHDRAW) {
                h.wallet.prepareWithdrawStep(AssetId("uclair"), amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            } else {
                h.wallet.prepareTransferStep(TransferRecipient(f.material.shieldedAddress, AssetId("uclair"), amount), f.prepared.intent.expiresAtUnix, selfView = false)
            }
            assertEquals(kind, operation.proof.intent.kind)
            val intent = h.intents.single()
            assertEquals(operation.operationId, intent.operationId)
            assertEquals(operation.payloadHash, intent.payloadHash)
            assertEquals(operation.action, intent.action)
            assertEquals(operation.canRelay, intent.canRelay)
            assertTrue(h.events.isEmpty())
            assertEquals(f.inputs.size, operation.details.inputCount)
            assertEquals(f.outputs.map { it.amount }, operation.details.payments.map { it.amount })
            assertEquals(operation.proof.intent.outputs.map { it.commitment }.toSet(), operation.ownedOutputCommitments(f.material.shieldedAddress.encoded))
            assertTrue(operation.ownedOutputCommitments("another-account").isEmpty())
            assertEquals("ClairveilTransactionDetails(<redacted>)", operation.details.toString())
            assertEquals(1, f.requests)
            assertEquals(1, f.witnessCalls)
            assertTrue(h.wallet.inventory(AssetId("uclair")).available.isEmpty())
            assertEquals("tx", operation.submit().txHash)
            assertEquals(listOf("journal-attempt", "journal-accepted"), h.events)
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.SUBMITTED })
            assertThrows(Exception::class.java) { runBlocking { operation.submit() } }
            assertThrows(Exception::class.java) { runBlocking { operation.discard() } }
        }
    }

    @Test
    fun independentReaderAndSpenderSeeTheSameReservedAmountThenReleaseOnDismissal(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val asset = AssetId("uclair")
            val amount = f.inputs.single().note.amount
            f.real.runtime.scanOverride = f.real.runtime.emptyPage(io.clairveil.core.scan.PrivacyScanCursorV1(f.real.runtime.chain))
            val home = ClairveilWalletReader.open(f.api, f.real.runtime.trust, f.material, h.notes, f.crypto, h.storage.reservationIndex)
            assertEquals(amount, home.refreshBalance(asset).available)
            val step = h.wallet.prepareWithdrawStep(asset, amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            step.use {
                assertFalse(it.requiresAnotherStep)
                assertEquals(f.prepared.intent.expiresAtUnix, it.expiresAtUnix)
                val pending = home.refreshBalance(asset)
                assertTrue(pending.isFullyVerified)
                assertEquals(amount, pending.verifiedUnspent)
                assertEquals(amount, pending.reserved)
                assertEquals(BaseUnits.ZERO, pending.available)
                assertEquals(pending.available, h.wallet.refreshBalance(asset).available)
                // The UI was dismissed; no signer or manual cleanup.
            }
            assertEquals(0, h.broadcasts)
            assertEquals(amount, home.refreshBalance(asset).available)
            assertThrows(IllegalStateException::class.java) { runBlocking { step.use { it.submit() } } }
        }
    }

    @Test fun cancellingARealApprovalScopeReleasesInputsWithoutSigning(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
            val task = async { op.use { ready.complete(Unit); kotlinx.coroutines.awaitCancellation() } }
            ready.await(); task.cancel(); task.join()
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
            assertEquals(0, h.broadcasts)
        }
    }

    @Test fun failedJournalCannotLeaveAnUnapprovableSpendReserved(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            h.recordIntent = { error("journal full") }
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix) }
            }
            assertEquals("journal full", error.message)
            assertEquals(0, h.broadcasts)
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
        }
    }

    @Test fun contradictoryConfirmedSpendAndUnusedQueryNeverProduceAnExactAvailableTotal(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val asset = AssetId("uclair")
            h.wallet.prepareWithdrawStep(asset, f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix).use { it.submit() }
            val scope = PrivacyNoteScope.auditV2(f.real.runtime.chain, "privacy", f.material.shieldedAddress.encoded, f.real.runtime.trust.networkNonce)
            h.storage.manager(scope).reconcileSpentNotes(h.notes.listTracked().map { it.copy(state = io.clairveil.storage.NoteSpendState.SPENT) })
            assertEquals(NoteReservationStatus.CONFIRMED_SPENT, h.reservations.listReservations().single().status)
            f.real.runtime.scanOverride = f.real.runtime.emptyPage(io.clairveil.core.scan.PrivacyScanCursorV1(f.real.runtime.chain))
            val balance = h.wallet.refreshBalance(asset)
            assertEquals(1, balance.unverifiedNoteCount)
            assertEquals(BaseUnits.ZERO, balance.verifiedUnspent)
            org.junit.Assert.assertNull(balance.available)
        }
    }

    @Test
    fun withdrawalPreparationRemainsAUserPaidTransferAndCannotBeRelayed(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.TRANSFER).use { f ->
            val h = Harness(f); h.seed()
            val operation = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.outputs[0].amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix, relayed = true, selfView = false)
            assertEquals(ClairveilTransactionAction.PREPARE_WITHDRAW, operation.action)
            assertFalse(operation.canRelay)
            assertTrue(operation.requiresAnotherStep)
            assertEquals(io.clairveil.core.disclosure.TransferDisclosurePolicy.ALL_PRIVATE, operation.outputDisclosure(0).policy)
            assertThrows(Exception::class.java) { runBlocking { operation.handoff() } }
            operation.discard()
            assertEquals(0, h.broadcasts)
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
        }
    }

    @Test
    fun helperNeedsEverySpentInputAndEveryAvailableOwnedOutputAtTheConfirmedHeight(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.TRANSFER).use { f ->
            val h = Harness(f); h.seed()
            val operation = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.outputs.first().amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix, selfView = false)
            val effects = requireNotNull(operation.helperEffects)
            assertThrows(IllegalStateException::class.java) { runBlocking { h.wallet.prepareAfterHelper(operation) { error("not confirmed") } } }
            h.receiptHeight = 20
            val receipt = operation.submit()
            val r = f.real.runtime
            r.scanOverride = r.emptyPage(io.clairveil.core.scan.PrivacyScanCursorV1(r.chain))
            var next = 0
            suspend fun attempt() = h.wallet.prepareAfterHelper(operation) { next++; operation }
            r.spent = effects.inputs.map { it.toHex() }.toSet()
            org.junit.Assert.assertNull(attempt())
            suspend fun output(i: Int, height: Long) {
                val note = f.outputs[i].withMetadata(origin = io.clairveil.core.note.NoteSource(height, "scan-hash"))
                h.notes.upsert(listOf(StoredNote(r.chain, effects.outputs[i], note, nullifier = note.verifiedIdentity().nullifier)))
            }
            output(0, 20)
            org.junit.Assert.assertNull(attempt())
            output(1, 19)
            org.junit.Assert.assertNull(attempt())
            output(1, 20)
            org.junit.Assert.assertNull(h.wallet.prepareAfterHelper(effects, receipt.txHash, receipt.copy(heightOrBlock = 21)) { error("behind") })
            assertThrows(IllegalArgumentException::class.java) { runBlocking { h.wallet.prepareAfterHelper(effects, "another-hash", receipt) { error("wrong receipt") } } }
            r.spent = setOf(effects.inputs.first().toHex())
            org.junit.Assert.assertNull(attempt())
            r.spent = effects.inputs.map { it.toHex() }.toSet()
            r.failNullifiers = IllegalStateException("offline")
            org.junit.Assert.assertNull(attempt())
            r.failNullifiers = null
            assertEquals(0, next)
            // The evidence is now sufficient to enter the callback, but it cannot return the old helper.
            assertThrows(IllegalStateException::class.java) { runBlocking { attempt() } }
            assertEquals(1, next)
            r.spent = r.spent + f.outputs.last().verifiedIdentity().nullifier.toHex()
            org.junit.Assert.assertNull(attempt())
            assertEquals(1, next)
            assertEquals(1, h.broadcasts)
        }
    }

    @Test
    fun finalWithdrawalHandoffRetainsItsRecipientAndConsumesLocalAuthority(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix, relayed = true)
            assertTrue(op.canRelay)
            assertArrayEquals(f.prepared.intent.principal, op.use { it.handoff() }.intent.principal)
            assertThrows(Exception::class.java) { runBlocking { op.submit() } }
            assertThrows(Exception::class.java) { runBlocking { op.discard() } }
            assertEquals(0, h.broadcasts)
            assertTrue(h.reservations.listReservations().all { it.metadata["relay_handed_off"] == "true" })
        }
    }

    @Test
    fun staleSpentUnknownAndInvalidProofNeverBecomeSpendAuthority(): Unit = runBlocking {
        for (mode in 0..3) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            when (mode) {
                0 -> f.real.runtime.spent = f.inputs.map { requireNotNull(it.nullifier).toHex() }.toSet()
                1 -> f.real.runtime.failNullifiers = IllegalStateException("offline")
                2 -> f.wrongProof = true
                3 -> f.real.runtime.observedChain = "another-chain"
            }
            assertThrows(Exception::class.java) { runBlocking { h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix) } }
            assertEquals(0, h.broadcasts)
            assertTrue(h.reservations.listReservations().none { it.status == NoteReservationStatus.PROOF_READY || it.status == NoteReservationStatus.SUBMITTED })
        }
    }

    @Test
    fun ambiguousBroadcastBlocksInputsAndNeverCreatesLocalSpentOrOutputNotes(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed(); h.sendError = true
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            assertThrows(Exception::class.java) { runBlocking { op.use { it.submit() } } }
            assertEquals(1, h.broadcasts)
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.UNKNOWN })
            assertEquals(1, h.notes.listTracked().size)
            assertTrue(h.wallet.inventory(AssetId("uclair")).available.isEmpty())
        }
    }

    @Test fun rootPrunedBetweenApprovalAndSubmissionStopsBeforeBroadcast(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            f.pathSnapshotHeight = -1
            assertThrows(IllegalArgumentException::class.java) { runBlocking { op.submit() } }
            assertEquals(0, h.broadcasts)
            assertTrue(h.events.isEmpty())
        }
    }

    @Test
    fun idleBlocksDoNotRequireTheRootCreationHeightToEqualTheCurrentQueryHeight(): Unit = runBlocking {
        for (height in listOf(0L, 11L, 20L)) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            f.pathSnapshotHeight = height
            val h = Harness(f); h.seed()
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            assertEquals(0L, f.queriedRootSnapshotHeight)
            assertEquals(20L, f.queriedPathStateHeight)
            op.discard()
        }
        for (height in listOf(-1L, 21L)) RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            f.pathSnapshotHeight = height
            val h = Harness(f); h.seed()
            assertThrows(Exception::class.java) { runBlocking { h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix) } }
            assertEquals(0, f.requests)
            assertEquals(0, h.broadcasts)
        }
    }

    @Test
    fun legacyManifestInventoryFlagCannotDisableValidPinnedV2Artifacts(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed(); f.real.runtime.manifestAvailable = false
            val op = h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            assertEquals(AuditKind.WITHDRAW, op.proof.intent.kind)
            op.discard()
        }
    }

    @Test
    fun zeroNoteHelperBuildsAUserPrincipalDepositWithoutRelayingOrReservingTheSpendInput(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            var calls = 0
            val funder = ByteArray(20) { 0x42 }
            val proving = ClairveilProving(
                io.clairveil.prover.v2.AuditFieldProver { request ->
                    calls++
                    assertEquals(AuditKind.DEPOSIT, request.publicInputs.circuit.kind)
                    assertEquals(java.math.BigInteger.ZERO, java.math.BigInteger(1, request.publicInputs.fields[15].toByteArray()))
                    val target = io.clairveil.core.audit.v2.AuditContextV2.publicTargetDigest(AuditKind.DEPOSIT, funder).toByteArray()
                    assertArrayEquals(ByteArray(16) + target.copyOf(16), request.publicInputs.fields[17].toByteArray())
                    assertArrayEquals(ByteArray(16) + target.copyOfRange(16, 32), request.publicInputs.fields[18].toByteArray())
                    error("Intent inspected; no proof or broadcast is performed by this test")
                },
                f.real.artifacts,
                JvmClairveilCryptography.forDevelopmentOnly()
            )
            val h = Harness(f, proving, funder); h.seed()
            assertThrows(Exception::class.java) { runBlocking { h.wallet.prepareWithdrawStep(AssetId("uclair"), BaseUnits.of(7), "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix, relayed = true) } }
            assertEquals(1, calls)
            assertEquals(0, h.broadcasts)
            assertTrue(h.reservations.listReservations().isEmpty())
        }
    }

    @Test
    fun batchApiSelectsBoundedInputsAndChangeForOneBatchWitnessWithoutLegacyTransferFallback(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.BATCH_TRANSFER).use { f ->
            var calls = 0
            val proving = ClairveilProving(
                io.clairveil.prover.v2.AuditFieldProver { request ->
                    calls++
                    assertEquals(AuditKind.BATCH_TRANSFER, request.publicInputs.circuit.kind)
                    assertEquals(java.math.BigInteger.ONE, java.math.BigInteger(1, request.publicInputs.fields[9].toByteArray()))
                    assertEquals(java.math.BigInteger.valueOf(2), java.math.BigInteger(1, request.publicInputs.fields[10].toByteArray()))
                    error("Witness inspected; actual four-circuit proof verification is covered separately")
                },
                f.real.artifacts,
                JvmClairveilCryptography.forDevelopmentOnly()
            )
            val h = Harness(f, proving); h.seed()
            val payment = TransferRecipient(f.material.shieldedAddress, AssetId("uclair"), f.outputs[0].amount)
            assertThrows(Exception::class.java) { runBlocking { h.wallet.prepareBatchTransfer(listOf(payment), f.prepared.intent.expiresAtUnix, selfView = false) } }
            assertEquals(1, calls)
            assertEquals(0, h.broadcasts)
            assertEquals(1, h.reservations.listReservations().size)
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.RELEASED })
        }
    }

    @Test(timeout = 60000)
    fun cancellationWhileReturningPreparedHandleDiscardsTheOtherwiseLostReservation(): Unit = runBlocking {
        RealWalletFixture.create(AuditKind.WITHDRAW).use { f ->
            val h = Harness(f); h.seed()
            val queue = java.util.concurrent.LinkedBlockingQueue<Runnable>()
            val dispatcher = object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) { queue.add(block) }
            }
            val parent = kotlinx.coroutines.Job()
            val scope = kotlinx.coroutines.CoroutineScope(parent + dispatcher)
            val pending = scope.async {
                h.wallet.prepareWithdrawStep(AssetId("uclair"), f.inputs.single().note.amount, "0x" + "31".repeat(20), f.prepared.intent.expiresAtUnix)
            }
            requireNotNull(queue.poll(10, java.util.concurrent.TimeUnit.SECONDS)).run()
            val returning = requireNotNull(queue.poll(30, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.PROOF_READY })
            pending.cancel()
            returning.run()
            pending.join()
            assertTrue(h.reservations.listReservations().all { it.status == NoteReservationStatus.REPLAN_REQUIRED })
            assertEquals(0, h.broadcasts)
            parent.cancel()
        }
    }
}
