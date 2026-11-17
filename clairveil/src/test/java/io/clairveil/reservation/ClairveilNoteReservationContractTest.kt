package io.clairveil.reservation

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.types.Bytes32
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilNoteReservationContractTest {
    @Test
    fun fixtureTransitionTablesMatchAndroidPolicy() {
        val contract = fixture()

        assertEquals(1, contract.getInt("version"))

        val activeStatuses = contract.getJSONArray("active_reservation_statuses").stringValues()
        activeStatuses.forEach { status ->
            assertTrue(NoteReservationPolicy.isActive(NoteReservationStatus.fromWire(status)))
        }

        val fixtureAllowed = contract.getJSONArray("allowed_transitions").transitionPairs()
        fixtureAllowed.forEach { (from, to) ->
            assertTrue(NoteReservationPolicy.canTransition(from, to))
        }
        NoteReservationStatus.entries.forEach { from ->
            NoteReservationStatus.entries.forEach { to ->
                if (NoteReservationPolicy.canTransition(from, to)) {
                    assertTrue("Fixture missing ${from.wireValue} -> ${to.wireValue}", from to to in fixtureAllowed)
                }
            }
        }

        contract.getJSONArray("rejected_transitions").transitionPairs().forEach { (from, to) ->
            assertFalse(NoteReservationPolicy.canTransition(from, to))
        }
    }

    @Test
    fun fixtureLeaseAndRuntimePoliciesMatchAndroidPolicy() {
        val contract = fixture()
        val lease = contract.getJSONObject("lease_transition_preconditions")
        val tokenRequired = lease.getJSONArray("token_required_for").transitionPairs()

        tokenRequired.forEach { (from, to) ->
            assertTrue(NoteReservationPolicy.requiresLeaseToken(from, to))
        }
        assertTrue(NoteReservationPolicy.requiresLeaseToken(NoteReservationStatus.PROVING, NoteReservationStatus.RESERVED))
        assertTrue(NoteReservationPolicy.canRecoverAfterLeaseExpiry(NoteReservationStatus.PROVING, NoteReservationStatus.REPLAN_REQUIRED))

        assertEquals(
            listOf(
                "tx_hash_or_tx_result",
                "expected_output_commitment",
                "expected_disclosure_digest",
                "expected_recipient_hash",
                "expected_amount_hash",
                "expected_denom",
                "batch_item_index",
                "batch_item_index_known"
            ),
            contract.getJSONArray("success_evidence_required").stringValues()
        )
    }

    @Test
    fun fixtureHashVectorsMatchAndroidHelpers() {
        val contract = fixture()
        contract
            .getJSONObject("nullifier_lookup_key")
            .getJSONArray("test_vectors")
            .objects()
            .forEach { vector ->
                val got = ClairveilNoteReservationManager.hmacSha256Hex(
                    key = vector.getString("index_key_utf8").encodeToByteArray(),
                    value = vector.getString("nullifier_utf8").encodeToByteArray()
                )
                assertEquals(vector.getString("lookup_key_hex"), got)
            }
    }

    @Test
    fun androidOperationHashHelpersRemainStable() {
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner",
            nullifierLookupIndexKey = "unused".encodeToByteArray()
        )
        val recipient =
            "clairs19x5u4mf4l4zqcpvr7d809fh4tjy5j50p2mwgky0nj38jpqpj7svndu3hqshu5e3s8w6pea5p30xek5p9flxjf7f44xh7cnfrlsd84pc7upgh3"

        assertEquals("8a3344bcbfdd71e8346f1fcc5d9d09d493c3345b0e94d26371f89b2574545d3c", manager.hashRecipient(recipient))
        assertEquals("fa14b3ac3570b4f16e94c12814363549fa35cbdd04948f7246a65dbfc085e114", manager.hashAmount("uclair", BigInteger("42")))
    }

    @Test
    fun reservationStoreRejectsDuplicateActiveLookupKeysAtomically() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore { 1_000L }
        val first = InitialNoteReservationRecord(
            reservationId = "reservation-a",
            operationId = "operation-a",
            ownerKeyId = "owner-a",
            nullifierLookupKey = "lookup-a",
            nullifierLookupKeyId = "hmac-sha256:v1",
            kind = "transfer",
            noteId = "note-a",
            amount = "1"
        )
        val duplicate = first.copy(reservationId = "reservation-b", operationId = "operation-b")

        assertThrows(IllegalArgumentException::class.java) {
            runSuspend { store.createReservationBatch(listOf(first, duplicate)) }
        }
        assertTrue(store.listReservations().isEmpty())
    }

    @Test
    fun managerRecordsRelayHandoffOnlyAfterProofReady() = runSuspend {
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = InMemoryClairveilNoteReservationStore { 1_000L },
            clockMillis = { 1_000L }
        )
        val input = spendableNote(7)
        val batch = manager.prepareSpendableReservation(
            notes = listOf(input),
            kind = ClairveilNoteReservationManager.KIND_RELAY_WITHDRAW
        )

        assertThrows(IllegalArgumentException::class.java) {
            runSuspend { manager.recordRelayHandoff(batch, payloadHash = "aa".repeat(32)) }
        }

        val proofReady = manager.markProofReady(batch, payloadHash = "aa".repeat(32))
        val handedOff = manager.recordRelayHandoff(proofReady, payloadHash = "aa".repeat(32))
        val record = handedOff.reservations.single()

        assertEquals(NoteReservationStatus.PROOF_READY, record.status)
        assertEquals("true", record.metadata["relay_handed_off"])
        assertEquals("false", record.metadata["no_broadcast_attempt"])
    }

    @Test
    fun relayHandoffCannotBeReplannedAsIfNoBroadcastBoundaryWasCrossed() = runSuspend {
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = InMemoryClairveilNoteReservationStore { 1_000L },
            clockMillis = { 1_000L }
        )
        val batch = manager.prepareSpendableReservation(
            notes = listOf(spendableNote(8)),
            kind = ClairveilNoteReservationManager.KIND_RELAY_WITHDRAW
        )
        val proofReady = manager.markProofReady(batch, payloadHash = "aa".repeat(32))
        val handedOff = manager.recordRelayHandoff(proofReady, payloadHash = "aa".repeat(32))

        assertThrows(IllegalArgumentException::class.java) {
            runSuspend { manager.markBroadcastRejected(handedOff, "user canceled after relay handoff") }
        }
        Unit
    }

    @Test
    fun submittedStateRequiresDurableBroadcastAttemptEvidence() = runSuspend {
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = InMemoryClairveilNoteReservationStore { 1_000L },
            clockMillis = { 1_000L }
        )
        val batch = manager.prepareSpendableReservation(
            notes = listOf(spendableNote(9)),
            kind = ClairveilNoteReservationManager.KIND_TRANSFER
        )
        val proofReady = manager.markProofReady(batch, payloadHash = "aa".repeat(32))

        assertThrows(IllegalArgumentException::class.java) {
            runSuspend { manager.markSubmitted(proofReady, txHash = "bb".repeat(32)) }
        }

        val broadcasting = manager.markBroadcastAttempting(proofReady, txHash = "bb".repeat(32))
        val submitted = manager.markSubmitted(broadcasting, txHash = "bb".repeat(32))

        assertEquals(NoteReservationStatus.SUBMITTED, submitted.reservations.single().status)
        assertEquals(1, submitted.reservations.single().broadcastAttemptCount)
        assertFalse(submitted.reservations.single().broadcastInFlight)
    }

    @Test
    fun reconcileSpentRequiresMatchingOperationSuccessEvidenceWhenEnabled() = runSuspend {
        val store = InMemoryClairveilNoteReservationStore { 1_000L }
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = store,
            clockMillis = { 1_000L }
        )
        val note = spendableNote(17)
        val recipient = ClairveilCore().derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(32) { (it + 3).toByte() }),
            context = "test-chain"
        ).shieldedAddress.encoded
        val expectedOutputCommitment = "cc".repeat(32)
        val expectedDisclosureDigest = "dd".repeat(32)
        val expectedRecipientHash = manager.hashRecipient(recipient, shieldedPrefix = "clairs")
        val expectedAmountHash = manager.hashAmount("uclair", BaseUnits.of(17))
        val batch = manager.prepareSpendableReservation(
            notes = listOf(note),
            kind = ClairveilNoteReservationManager.KIND_BATCH_TRANSFER
        )
        val proofReady = manager.markProofReady(
            batch = batch,
            payloadHash = "aa".repeat(32),
            successEvidence = NoteReservationProofReadyEvidence(
                expectedOutputCommitment = expectedOutputCommitment,
                expectedDisclosureDigest = expectedDisclosureDigest,
                expectedRecipientHash = expectedRecipientHash,
                expectedAmount = "17",
                expectedAmountHash = expectedAmountHash,
                expectedDenom = "uclair",
                batchItemIndex = 0,
                batchItemIndexKnown = true,
                operationSuccessEvidenceRequired = true
            )
        )
        val broadcasting = manager.markBroadcastAttempting(proofReady, txHash = "bb".repeat(32))
        manager.markSubmitted(broadcasting, txHash = "bb".repeat(32))

        val reconciled = store.reconcileSpentByLookupKeys(
            ownerKeyId = "owner-a",
            spentNotes = listOf(
                SpentReservationEvidence(
                    lookupKey = manager.lookupKeyForNullifier(checkNotNull(note.nullifier)),
                    operationSuccessEvidence = NoteReservationOperationSuccessEvidence(
                        txHash = "bb".repeat(32),
                        outputCommitment = expectedOutputCommitment,
                        disclosureDigest = expectedDisclosureDigest,
                        recipientHash = expectedRecipientHash,
                        amount = "17",
                        amountHash = expectedAmountHash,
                        denom = "uclair",
                        batchItemIndex = 0,
                        batchItemIndexKnown = true,
                        txSucceeded = true
                    )
                )
            )
        )

        val record = reconciled.single()
        assertEquals(NoteReservationStatus.CONFIRMED_SPENT, record.status)
        assertEquals(NoteOperationStatus.SUCCEEDED.wireValue, record.metadata["operation_status"])
        assertEquals("true", record.metadata["operation_success_evidence_matches"])
    }

    @Test
    fun releaseReservedOrProvingClearsLeaseAndMovesToReleased() = runSuspend {
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = InMemoryClairveilNoteReservationStore { 1_000L },
            clockMillis = { 1_000L }
        )
        val batch = manager.prepareSpendableReservation(
            notes = listOf(spendableNote(11)),
            kind = ClairveilNoteReservationManager.KIND_TRANSFER
        )

        val released = manager.releaseReservedOrProving(batch).single()

        assertEquals(NoteReservationStatus.RELEASED, released.status)
        assertEquals("", released.leaseOwner)
        assertEquals("", released.leaseToken)
        assertEquals(0L, released.leaseUntilMillis)
    }

    @Test
    fun renewLeaseExtendsActiveReservationHeartbeat() = runSuspend {
        var now = 1_000L
        val manager = ClairveilNoteReservationManager(
            ownerKeyId = "owner-a",
            nullifierLookupIndexKey = "index-key".encodeToByteArray(),
            store = InMemoryClairveilNoteReservationStore { now },
            leaseDurationMillis = 9_000L,
            clockMillis = { now }
        )
        val batch = manager.prepareSpendableReservation(
            notes = listOf(spendableNote(13)),
            kind = ClairveilNoteReservationManager.KIND_TRANSFER
        )
        now = 4_000L

        val renewed = manager.renewLease(batch)

        assertEquals(13_000L, renewed.leaseUntilMillis)
        assertEquals(3_000L, manager.heartbeatIntervalMillis(leaseUntilMillis = renewed.leaseUntilMillis))
        assertEquals(4_000L, renewed.reservations.single().lastHeartbeatAtMillis)
    }

    private fun spendableNote(amount: Long): SpendableNote {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(32) { (it + 1).toByte() }),
            context = "test-chain"
        )
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        val commitment = core.noteCommitment(note)
        val nullifier = core.nullifier(note)
        return SpendableNote(
            note = note,
            commitment = commitment,
            merklePath = MerklePath(root = Bytes32.from(ByteArray(32)), siblings = emptyList(), leafIndex = 0L),
            nullifier = nullifier
        )
    }

    private fun fixture(): JSONObject {
        val resource = checkNotNull(
            javaClass.classLoader?.getResource("conformance/privacy_note_reservation_contract.json")
        ) {
            "Missing privacy_note_reservation_contract.json"
        }
        return JSONObject(resource.readText())
    }

    private fun JSONArray.stringValues(): List<String> =
        (0 until length()).map { index -> getString(index) }

    private fun JSONArray.objects(): List<JSONObject> =
        (0 until length()).map { index -> getJSONObject(index) }

    private fun JSONArray.transitionPairs(): Set<Pair<NoteReservationStatus, NoteReservationStatus>> =
        (0 until length()).mapTo(LinkedHashSet()) { index ->
            val transition = getJSONArray(index)
            NoteReservationStatus.fromWire(transition.getString(0)) to
                NoteReservationStatus.fromWire(transition.getString(1))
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
