package io.clairveil.sample.presentation

import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.reservation.NoteReservationRecord
import io.clairveil.sample.wallet.SampleSession
import io.clairveil.storage.StoredNote
import org.json.JSONObject
import java.math.BigInteger

internal data class SampleState(
    val session: SampleSession? = null,
    val busy: Boolean = false,
    val marooResult: String = "",
    val phase: String = "No profile",
    val connected: Boolean = false,
    val proverReady: Boolean = false,
    val transparent: BigInteger? = null,
    val shielded: PrivacyBalanceSnapshot? = null,
    val reservations: List<NoteReservationRecord> = emptyList(),
    val history: List<JSONObject> = emptyList(),
    val diagnostics: String = "",
    val log: String = "",
    val approval: StepApproval? = null,
    val message: String? = null,
    val revision: Long = 0
) {
    val available: BigInteger? get() = shielded?.available?.value
    val notes: List<StoredNote> get() = shielded?.notes.orEmpty()
}
