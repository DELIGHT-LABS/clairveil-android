package io.clairveil.core

public data class ScanCursor(
    public val chainId: String,
    public val heightOrBlock: Long = 0,
    public val pageToken: String? = null,
    public val limit: Int? = null,
    public val sequence: Long = 0,
    public val eventTypes: List<String> = emptyList()
) {
    init {
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor chain id must not be blank"
        }
        clairveilRequire(heightOrBlock >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor height/block must be non-negative"
        }
        clairveilRequire(limit == null || limit > 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor limit must be positive"
        }
        clairveilRequire(sequence >= 0, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor sequence must be non-negative"
        }
        clairveilRequire(eventTypes.none { it.isBlank() }, ClairveilErrorCode.INVALID_CURSOR) {
            "Cursor event types must not contain blank values"
        }
    }
}

public sealed class NormalizedPrivacyEvent {
    public abstract val heightOrBlock: Long
    public abstract val txHash: String

    public data class Deposit(
        override val heightOrBlock: Long,
        override val txHash: String,
        public val commitment: Bytes32,
        public val encryptedNote: EncryptedNote
    ) : NormalizedPrivacyEvent()

    public data class ShieldedTransfer(
        override val heightOrBlock: Long,
        override val txHash: String,
        public val commitments: List<Bytes32>,
        public val encryptedNotes: List<EncryptedNote>,
        public val nullifiers: List<Bytes32>,
        public val userPrivacyPolicy: Int = 0,
        public val userDisclosureMode: Int = 0,
        public val preparedUserDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedAuditDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val preparedSelfViewDisclosure: PreparedDisclosure = PreparedDisclosure(digest = null),
        public val userDisclosure: DisclosurePayload? = null,
        public val auditDisclosure: DisclosurePayload? = null
    ) : NormalizedPrivacyEvent()
}

public data class RecoveredNote(
    public val note: ClairveilNote,
    public val commitment: Bytes32,
    public val source: NoteSource
)

public data class NoteScanResult(
    public val recoveredNotes: List<RecoveredNote>,
    public val spentNullifiers: List<Bytes32>,
    public val latestHeightOrBlock: Long
)

public class ClairveilEventDecryptor(
    private val core: ClairveilCore = ClairveilCore()
) {
    public fun decrypt(events: List<NormalizedPrivacyEvent>, material: PrivacyMaterial): NoteScanResult {
        val notes = mutableListOf<RecoveredNote>()
        val nullifiers = mutableListOf<Bytes32>()
        var latest = 0L
        for (event in events) {
            latest = maxOf(latest, event.heightOrBlock)
            when (event) {
                is NormalizedPrivacyEvent.Deposit -> {
                    recover(event.encryptedNote, event.commitment, event, material)?.let(notes::add)
                }
                is NormalizedPrivacyEvent.ShieldedTransfer -> {
                    nullifiers += event.nullifiers
                    event.encryptedNotes.forEachIndexed { index, encryptedNote ->
                        val commitment = event.commitments.getOrNull(index)
                        if (commitment != null) {
                            recover(encryptedNote, commitment, event, material)?.let(notes::add)
                        }
                    }
                }
            }
        }
        return NoteScanResult(
            recoveredNotes = notes,
            spentNullifiers = nullifiers,
            latestHeightOrBlock = latest
        )
    }

    private fun recover(
        encryptedNote: EncryptedNote,
        expectedCommitment: Bytes32,
        event: NormalizedPrivacyEvent,
        material: PrivacyMaterial
    ): RecoveredNote? {
        val note = core.decryptNote(encryptedNote, material) ?: return null
        val commitment = core.noteCommitment(note)
        if (commitment != expectedCommitment) return null
        return RecoveredNote(
            note = note.copy(source = NoteSource(event.heightOrBlock, event.txHash)),
            commitment = commitment,
            source = NoteSource(event.heightOrBlock, event.txHash)
        )
    }
}
