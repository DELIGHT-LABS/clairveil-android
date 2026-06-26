package io.clairveil.evm

import io.clairveil.core.AssetId
import io.clairveil.core.Bytes32
import io.clairveil.core.matchesAssetId

public data class ClairveilEvmSession(
    public val account: ClairveilEvmAccount,
    public val recoveredNotes: List<ClairveilEvmRecoveredNote> = emptyList()
) {
    public val transparentAddress: String get() = account.transparentAddress
    public val accountAddress: String get() = account.accountAddress
    public val shieldedAddress: String get() = account.material.shieldedAddress.encoded

    public fun withRecoveredNotes(notes: List<ClairveilEvmRecoveredNote>): ClairveilEvmSession =
        copy(recoveredNotes = ClairveilEvmNotes.sort(notes))

    public fun withScanResult(scan: ClairveilEvmScanResult): ClairveilEvmSession =
        copy(recoveredNotes = ClairveilEvmNotes.merge(recoveredNotes, scan))

    public fun withSpentNullifiers(spentNullifiers: Set<Bytes32>): ClairveilEvmSession =
        copy(recoveredNotes = ClairveilEvmNotes.applySpentNullifiers(recoveredNotes, spentNullifiers))

    public fun spendableNotes(denom: String): List<ClairveilEvmRecoveredNote> =
        recoveredNotes.filter { it.spendable() && it.note.matchesAssetId(AssetId(denom)) }
}

public object ClairveilEvmNotes {
    public fun merge(
        existing: List<ClairveilEvmRecoveredNote>,
        scan: ClairveilEvmScanResult
    ): List<ClairveilEvmRecoveredNote> {
        val merged = linkedMapOf<Bytes32, ClairveilEvmRecoveredNote>()
        existing.forEach { note -> merged[note.commitment] = note }
        scan.notes.forEach { note ->
            val previous = merged[note.commitment]
            merged[note.commitment] = note.copy(isSpent = note.isSpent || previous?.isSpent == true)
        }
        return applySpentNullifiers(merged.values.toList(), scan.spentNullifiers)
    }

    public fun applySpentNullifiers(
        notes: List<ClairveilEvmRecoveredNote>,
        spentNullifiers: Set<Bytes32>
    ): List<ClairveilEvmRecoveredNote> =
        sort(notes.map { note -> note.copy(isSpent = note.isSpent || note.nullifier in spentNullifiers) })

    public fun sort(notes: List<ClairveilEvmRecoveredNote>): List<ClairveilEvmRecoveredNote> =
        notes.sortedWith(compareBy<ClairveilEvmRecoveredNote> { it.heightOrBlock ?: 0L }.thenBy { it.txHash.orEmpty() })
}
