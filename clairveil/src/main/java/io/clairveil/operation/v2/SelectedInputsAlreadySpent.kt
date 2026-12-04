package io.clairveil.operation.v2

import io.clairveil.core.types.Bytes32

/** Exact pinned evidence, before an opted-in attempt reserved inputs or disclosed a witness. */
internal class SelectedInputsAlreadySpent(val nullifiers: Set<Bytes32>) :
    IllegalArgumentException("Selected V2 inputs already spent")
