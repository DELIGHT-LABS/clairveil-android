package io.clairveil.core.query

import io.clairveil.core.types.Bytes32

/** Missing, duplicate, extra, unknown or failed evidence is never permission to spend. */
public suspend fun ClairveilV2ReadQueries.requireVerifiedUnspentAtHeight(nullifiers: List<Bytes32>, stateHeight: Long) {
    require(stateHeight > 0 && nullifiers.distinct().size == nullifiers.size)
    if (nullifiers.isEmpty()) return
    val statuses = checkNullifiersAtHeight(nullifiers.toList(), stateHeight)
    require(statuses.size == nullifiers.size && statuses.map { it.nullifier }.toSet() == nullifiers.toSet()) {
        "Nullifier response must cover exactly the selected V2 inputs"
    }
    require(statuses.all { it.verifiedUnspent }) { "Every selected V2 input must be verified unspent" }
}
