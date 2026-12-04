package io.clairveil.operation

import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.types.Bytes32
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import java.util.Collections

/** A bounded scan of one asset at one validated chain height, combined with the local reservations at read time. */
public class PrivacyBalanceSnapshot internal constructor(
    public val asset: AssetId,
    public val runtime: V2RuntimeSnapshot,
    public val cursor: PrivacyScanCursorV1,
    public val scanComplete: Boolean,
    notes: List<StoredNote>,
    /** Null means the host did not attach the spending account's reservation index. */
    public val reserved: BaseUnits?,
    blockedCommitments: Set<Bytes32>?,
    internal val projectionScope: PrivacyNoteScope?
) {
    @JvmOverloads
    internal constructor(
        asset: AssetId,
        runtime: V2RuntimeSnapshot,
        cursor: PrivacyScanCursorV1,
        scanComplete: Boolean,
        notes: List<StoredNote>,
        reserved: BaseUnits?,
        blockedCommitments: Set<Bytes32>? = null
    ) : this(asset, runtime, cursor, scanComplete, notes, reserved, blockedCommitments, null)

    /** Private local note details. Do not log, serialize or send this object to a dapp. */
    public val notes: List<StoredNote> = Collections.unmodifiableList(ArrayList(notes))
    public val stateHeight: Long get() = runtime.stateHeight
    public val unverifiedNoteCount: Int = notes.count { it.state == NoteSpendState.UNKNOWN || it.state == NoteSpendState.UNVERIFIED }
    public val verifiedUnspent: BaseUnits = notes.fold(BaseUnits.ZERO) { sum, row -> if (row.state == NoteSpendState.VERIFIED_UNSPENT) sum + row.note.amount else sum }

    /** Complete chain evidence for this asset at stateHeight; does not imply that a reservation index is attached. */
    public val isFullyVerified: Boolean get() = scanComplete && unverifiedNoteCount == 0

    /** Exact available total at read time, never a partial zero. Null until discovery, evidence and the reservation index are all available. */
    public val available: BaseUnits? = if (isFullyVerified && reserved != null) verifiedUnspent - reserved else null

    /** Same-height inputs for a preview. Null without full evidence or a reservation index; excludes reserved zero-value helpers too. */
    public val availableNotes: List<StoredNote>? = blockedCommitments?.takeIf { available != null }?.let { blocked ->
        Collections.unmodifiableList(this.notes.filter { it.state == NoteSpendState.VERIFIED_UNSPENT && it.commitment !in blocked })
    }

    override fun toString(): String = "PrivacyBalanceSnapshot(<redacted>)"
}
