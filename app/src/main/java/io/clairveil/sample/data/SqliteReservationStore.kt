package io.clairveil.sample.data

import io.clairveil.reservation.ClairveilNoteReservationStore
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.reservation.InitialNoteReservationRecord
import io.clairveil.reservation.NoteReservationFilter
import io.clairveil.reservation.NoteReservationRecord
import io.clairveil.reservation.NoteReservationTransition
import io.clairveil.reservation.SpentReservationEvidence
import org.json.JSONObject

/** SQLite owns atomic persistence; SDK owns every lifecycle/lease/evidence rule. */
internal class SqliteReservationStore(private val db: SampleDatabase, private val namespace: String) : ClairveilNoteReservationStore {
    private suspend fun <T> work(write: Boolean, block: suspend (InMemoryClairveilNoteReservationStore) -> T): T {
        val operation: suspend (JSONObject) -> T = { state ->
            val records = SampleJson.gson.fromJson(state.optString("records", "[]"), Array<NoteReservationRecord>::class.java).toList()
            val engine = InMemoryClairveilNoteReservationStore.restore(records)
            val result = block(engine)
            if (write) state.put("records", SampleJson.gson.toJson(engine.listReservations()))
            result
        }
        return if (write) db.update(namespace, operation) else db.read(namespace, operation)
    }
    override suspend fun listReservations(filter: NoteReservationFilter): List<NoteReservationRecord> = work(false) { it.listReservations(filter) }
    override suspend fun getReservation(reservationId: String): NoteReservationRecord = work(false) { it.getReservation(reservationId) }
    override suspend fun createReservationBatch(records: List<InitialNoteReservationRecord>): List<NoteReservationRecord> = work(true) { it.createReservationBatch(records) }
    override suspend fun compareAndSetReservationStatusBatch(transitions: List<NoteReservationTransition>): List<NoteReservationRecord> = work(true) { it.compareAndSetReservationStatusBatch(transitions) }
    override suspend fun releaseReservationBatch(reservationIds: List<String>, ownerKeyId: String, leaseOwner: String, leaseToken: String): List<NoteReservationRecord> = work(true) { it.releaseReservationBatch(reservationIds, ownerKeyId, leaseOwner, leaseToken) }
    override suspend fun findActiveReservationByLookupKey(ownerKeyId: String, lookupKey: String): NoteReservationRecord? = work(false) { it.findActiveReservationByLookupKey(ownerKeyId, lookupKey) }
    override suspend fun findReservationsByLookupKey(ownerKeyId: String, lookupKey: String): List<NoteReservationRecord> = work(false) { it.findReservationsByLookupKey(ownerKeyId, lookupKey) }
    override suspend fun reconcileSpentByLookupKeys(ownerKeyId: String, spentNotes: List<SpentReservationEvidence>): List<NoteReservationRecord> = work(true) { it.reconcileSpentByLookupKeys(ownerKeyId, spentNotes) }
}
