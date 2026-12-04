package io.clairveil.core.query

import io.clairveil.core.runtime.PrivacyBlockId

/** Null means the deployment does not expose block identities. Never substitute a height or time for a block hash. */
public interface PrivacyBlockSource {
    public suspend fun blockId(height: Long? = null): PrivacyBlockId?
}

/** A previously pinned read cannot silently fall back to evidence tied only to a height. */
internal suspend fun ClairveilV2ReadQueries.requireCanonicalBlock(block: PrivacyBlockId?, message: String) {
    if (block != null) check((this as? PrivacyBlockSource)?.blockId(block.height) == block) { message }
}
