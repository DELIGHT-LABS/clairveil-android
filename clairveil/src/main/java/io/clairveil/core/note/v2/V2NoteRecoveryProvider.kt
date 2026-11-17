package io.clairveil.core.note.v2

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.types.Bytes32

/** Secret-operation boundary. Production hosts can inject a reviewed native implementation. */
public interface V2NoteRecoveryProvider {
    public fun recover(recovery: V2NoteRecovery, material: PrivacyMaterial, expectedCommitment: Bytes32, outputIndex: Int, assetId: AssetId? = null): ClairveilNote?
}
