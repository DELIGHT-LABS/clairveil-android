package io.clairveil.sample.data

import io.clairveil.core.asset.AssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.ClairveilNoteStoreScanCommit
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.PrivacyScanCheckpoint
import io.clairveil.storage.StoredNote
import io.clairveil.storage.StoredNoteRecordCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** One encrypted SQLite row is the atomic note + partial-event checkpoint partition. */
internal class SqliteNoteStore(private val db: SampleDatabase, private val namespace: String, private val scope: PrivacyNoteScope) : ClairveilNoteStore {
    private val initialization = Mutex()
    private var initialized = false
    private val owner = listOf(scope.chainId, scope.pool, scope.shieldedAddress, scope.format.name, scope.networkDigest!!.toHex()).joinToString("\n")
    private suspend fun initialize() = initialization.withLock {
        if (!initialized) {
            db.update(namespace) { state ->
                require(state.length() == 0 || state.getString("owner") == owner) { "Stored wallet scope mismatch" }
                state.put("owner", owner)
                val rows = state.optJSONArray("notes") ?: JSONArray()
                val demoted = List(rows.length()) { StoredNoteRecordCodec.encode(StoredNoteRecordCodec.decode(rows.getString(it), scope), scope) }
                state.put("notes", JSONArray(demoted))
            }
            initialized = true
        }
    }
    private suspend fun engine(state: JSONObject): InMemoryClairveilNoteStore {
        require(state.getString("owner") == owner)
        val engine = InMemoryClairveilNoteStore()
        engine.bindScope(scope)
        val rows = state.getJSONArray("notes")
        val notes = List(rows.length()) {
            val raw = rows.getString(it)
            // Initialization already demoted persisted unspent claims; subsequent writes are fresh runtime evidence.
            StoredNoteRecordCodec.decode(raw, scope).copy(state = NoteSpendState.valueOf(JSONObject(raw).getString("state")))
        }
        val checkpoint = checkpoint(state)
        engine.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, notes, privacyScanCursor = checkpoint.cursor, privacyScanValidationState = checkpoint.validation, scope = scope))
        return engine
    }
    private fun checkpoint(state: JSONObject): PrivacyScanCheckpoint {
        require(state.getString("owner") == owner)
        val saved = state.optString("checkpoint").takeIf { it.isNotBlank() }?.let { SampleJson.gson.fromJson(it, SampleCheckpoint::class.java) }
        require((saved?.cursor == null) == (saved?.validation == null))
        return PrivacyScanCheckpoint(saved?.cursor, saved?.validation)
    }
    private suspend fun <T> work(write: Boolean, block: suspend (InMemoryClairveilNoteStore) -> T): T {
        initialize()
        val operation: suspend (JSONObject) -> T = { state ->
            val engine = engine(state)
            val result = block(engine)
            if (write) {
                state.put("notes", JSONArray(engine.listTracked().map { StoredNoteRecordCodec.encode(it, scope) }))
                val checkpoint = engine.readPrivacyScanCheckpoint(scope.chainId)
                state.put("checkpoint", SampleJson.gson.toJson(SampleCheckpoint(checkpoint.cursor, checkpoint.validation)))
            }
            result
        }
        return if (write) db.update(namespace, operation) else db.read(namespace, operation)
    }
    override suspend fun bindScope(scope: PrivacyNoteScope) { require(scope == this.scope); initialize() }
    override suspend fun upsert(notes: List<StoredNote>) { work(true) { it.upsert(notes) } }
    override suspend fun markSpent(nullifiers: List<Bytes32>) { work(true) { it.markSpent(nullifiers) } }
    override suspend fun setNullifierStatuses(statuses: List<NullifierStatus>) { work(true) { it.setNullifierStatuses(statuses) } }
    override suspend fun listTracked(assetId: AssetId?): List<StoredNote> = work(false) { it.listTracked(assetId) }
    override suspend fun listSpendable(assetId: AssetId): List<StoredNote> = work(false) { it.listSpendable(assetId) }
    override suspend fun readPrivacyScanCheckpoint(chainId: String): PrivacyScanCheckpoint { require(chainId == scope.chainId); initialize(); return db.read(namespace) { checkpoint(it) } }
    override suspend fun commitScan(update: ClairveilNoteStoreScanCommit) { work(true) { it.commitScan(update) } }
    override suspend fun rollbackTo(heightOrBlock: Long) { work(true) { it.rollbackTo(heightOrBlock) } }
    suspend fun resetScan() {
        initialize()
        db.update(namespace) { require(it.getString("owner") == owner); it.put("notes", JSONArray()); it.remove("checkpoint") }
    }
}
