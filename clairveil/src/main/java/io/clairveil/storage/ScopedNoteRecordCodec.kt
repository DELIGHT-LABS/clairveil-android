package io.clairveil.storage

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNote
import java.io.Closeable

/** A bounded, process-local plaintext cache for one unlocked note partition. Close on logout. */
public class ScopedNoteRecordCodec @JvmOverloads constructor(
    private val scope: PrivacyNoteScope,
    private val capacity: Int = 256
) : Closeable {
    init { require(capacity > 0) }

    private val origins = LinkedHashMap<String, ClairveilNote>(16, 0.75f, true)
    private var closed = false
    internal var payloadDecodes: Long = 0
        private set

    /** Rechecks schema, scope, commitment, nullifier and mutable row metadata, even on a hit. */
    @Synchronized
    public fun decode(encoded: String, expectedScope: PrivacyNoteScope): StoredNote {
        requireScope(expectedScope)
        var pending: Pair<String, ClairveilNote>? = null
        val row = StoredNoteRecordCodec.decode(encoded, scope) { canonicalHex, partition ->
            origins[canonicalHex] ?: StoredNoteRecordCodec.decodeOrigin(canonicalHex, partition).also {
                payloadDecodes++
                pending = canonicalHex to it
            }
        }
        pending?.let { (key, note) -> remember(key, note) }
        return row
    }

    /** Seed the same cache when persisting a freshly scanned note, after validating its envelope. */
    @Synchronized
    public fun encode(record: StoredNote, expectedScope: PrivacyNoteScope): String {
        requireScope(expectedScope)
        return StoredNoteRecordCodec.encode(record, scope) { canonicalHex ->
            // The binary format normalizes an empty memo to null and carries coordinates, not a prefix.
            if (record.note.memo != "" && record.note.recipient.encoded == scope.shieldedAddress) {
                remember(canonicalHex, record.note.withMetadata(origin = null))
            }
        }
    }

    private fun remember(key: String, note: ClairveilNote) {
        origins[key] = note
        if (origins.size > capacity) origins.entries.iterator().run { next(); remove() }
    }

    private fun requireScope(expectedScope: PrivacyNoteScope) {
        check(!closed) { "Note codec is closed" }
        if (expectedScope != scope) throw ClairveilException(ClairveilErrorCode.STORAGE_SCOPE_MISMATCH, "Codec belongs to another partition")
    }

    @Synchronized
    override fun close() {
        closed = true
        origins.clear()
    }
}
