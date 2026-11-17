package io.clairveil.storage

import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanValidationStateSnapshotV2
import io.clairveil.core.scan.PrivacyScanValidationStateV2
import io.clairveil.core.types.Bytes32

public data class ClairveilNoteStoreScanCommit(
    public val chainId: String,
    public val notes: List<StoredNote> = emptyList(),
    public val nullifierStatuses: List<NullifierStatus> = emptyList(),
    public val spentNullifiers: List<Bytes32> = emptyList(),
    public val privacyScanCursor: PrivacyScanCursorV1? = null,
    public val privacyScanValidationState: PrivacyScanValidationStateSnapshotV2? = null,
    public val expectedPrivacyCursor: PrivacyScanCursorV1? = null,
    public val scope: PrivacyNoteScope? = null
) {
    init {
        require(chainId.isNotBlank()) { "chainId must not be blank" }
        require(scope == null || scope.chainId == chainId) { "Scan scope must match its chain" }
        require(privacyScanCursor == null || privacyScanCursor.chainId == chainId) {
            "privacyScanCursor chainId must match commit chainId"
        }
        require(notes.all { it.chainId == chainId }) {
            "all stored notes must match commit chainId"
        }
        require(privacyScanValidationState == null || privacyScanValidationState.version == PrivacyScanValidationStateV2.VERSION) {
            "Unsupported privacy scan checkpoint version"
        }
    }
}
