package io.clairveil.core.query

import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageV2
import io.clairveil.core.types.Bytes32

/** Snapshot-bound reads used by the shared V2 scanner, independent of a transport or chain adapter. */
public interface ClairveilV2ReadQueries {
    public suspend fun getPrivacyScanAtHeight(cursor: PrivacyScanCursorV1, stateHeight: Long): PrivacyScanPageV2
    public suspend fun checkNullifiersAtHeight(nullifiers: List<Bytes32>, stateHeight: Long): List<NullifierStatus>
}
