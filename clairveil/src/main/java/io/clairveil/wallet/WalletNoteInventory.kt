package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.asset.AssetId
import io.clairveil.core.merkle.MerklePath
import io.clairveil.core.note.SpendableNote
import io.clairveil.core.note.withResolvedAssetId
import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.reservation.ClairveilNoteReservationManager
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote

internal fun StoredNote.asCandidate() = SpendableNote(note, commitment, MerklePath(commitment, emptyList(), 0), requireNotNull(nullifier))

internal class WalletNoteInventory(
    private val reader: ClairveilV2Reader,
    private val api: ClairveilPrivacyReadApi,
    private val material: PrivacyMaterial,
    private val store: ClairveilNoteStore,
    private val reservations: ClairveilNoteReservationManager,
    private val scope: PrivacyNoteScope
) {
    suspend fun available(asset: AssetId): List<SpendableNote> = reader.inventory(material, asset).available.map(StoredNote::asCandidate)

    /** Local planning hints only: the selected companion still needs bound chain inclusion and a fresh unspent check. */
    suspend fun localHelperCandidates(asset: AssetId, excludedInputNullifiers: Set<Bytes32>): List<StoredNote> {
        material.requireOpen()
        // A reopened store deliberately forgets "verified unspent". It still knows the note.
        val candidates = store.listTracked(asset).filter {
            it.state != NoteSpendState.SPENT && it.spentAtHeightOrBlock == null && it.nullifier != null && it.nullifier !in excludedInputNullifiers
        }.map { row ->
            val note = row.note.withResolvedAssetId(asset)
            require(row.chainId == scope.chainId && row.format == scope.format && note.assetId == asset && note.recipient == material.shieldedAddress) {
                "Helper companion belongs to a different wallet or asset"
            }
            row.copy(note = note)
        }
        val blocked = reservations.blockedStoredNotes(candidates)
        return candidates.filterNot { it.commitment in blocked }
    }

    suspend fun withPaths(selected: List<SpendableNote>, snapshot: AuditProofSnapshot): List<SpendableNote> {
        require(selected.isNotEmpty() && selected.size <= 16 && selected.map { it.commitment }.distinct().size == selected.size)
        val tree = api.getTreeStateAtHeight(snapshot.runtime.stateHeight)
        // Empty blocks advance the query height without changing the root's creation height.
        val paths = api.getCommitmentPathsAtRoot(selected.map { it.commitment }, tree.root, stateHeight = snapshot.runtime.stateHeight)
        require(paths.root == tree.root && paths.snapshotHeight in 0..snapshot.runtime.stateHeight && paths.leafCount == tree.size)
        require(paths.paths.size == selected.size && paths.paths.map { it.commitment }.toSet() == selected.map { it.commitment }.toSet()) { "Incomplete or unrelated commitment paths" }
        val byCommitment = paths.paths.associateBy { it.commitment }
        return selected.map { note ->
            val path = requireNotNull(byCommitment[note.commitment])
            require(path.leafIndex in 0 until tree.size && path.siblings.size == 32)
            val expected = List(32) { ((path.leafIndex ushr it) and 1).toInt() }
            require(path.pathHelper == expected) { "Merkle path helper/index mismatch" }
            note.copy(merklePath = MerklePath(tree.root, path.siblings.toList(), path.leafIndex, expected))
        }
    }
}
