package io.clairveil.storage

import io.clairveil.core.runtime.PrivacyBlockId

/** Optional durable CAS for scans whose event cursor can remain unchanged across many blocks. */
public interface VersionedPrivacyScanStore : ClairveilNoteStore {
    public suspend fun readScanVersion(chainId: String): PrivacyScanVersion

    /** In ONE transaction compare revision and cursor, write rows/evidence/checkpoint, then advance revision. */
    public suspend fun commitScanAt(update: ClairveilNoteStoreScanCommit, expectedRevision: Long, observedHeight: Long, block: PrivacyBlockId?): Long
}
