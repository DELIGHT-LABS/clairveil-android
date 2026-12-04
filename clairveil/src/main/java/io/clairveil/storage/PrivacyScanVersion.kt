package io.clairveil.storage

import io.clairveil.core.runtime.PrivacyBlockId

/** Read all four fields in one transaction. A rollback also advances revision (no ABA reuse). */
public data class PrivacyScanVersion(
    val checkpoint: PrivacyScanCheckpoint,
    val revision: Long,
    val observedHeight: Long,
    val block: PrivacyBlockId?
) {
    init { require(revision >= 0 && observedHeight >= 0 && (block == null || block.height == observedHeight)) }
}
