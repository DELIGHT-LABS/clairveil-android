package io.clairveil.core.note.v2

import io.clairveil.core.types.Bytes32

/** Immutable plaintext facts only. Neither value is evidence of inclusion or current spendability. */
internal class V2NoteIdentity(val commitment: Bytes32, val nullifier: Bytes32)
