package io.clairveil.wallet

import io.clairveil.core.ClairveilCore
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.NoteSource
import io.clairveil.core.runtime.PrivacyBlockId
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.transaction.TxResult
import io.clairveil.core.types.Bytes32
import io.clairveil.operation.PrivacySubmissionObserver
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.runtime.PinnedRuntimeQueries
import io.clairveil.reservation.InMemoryClairveilNoteReservationStore
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote
import io.clairveil.support.RealWalletFixture
import org.json.JSONObject
import java.math.BigInteger

internal class HelperWithdrawalFixture(val f: RealWalletFixture) {
    val r = f.real.runtime
    val scope = PrivacyNoteScope.auditV2(r.chain, "privacy", f.material.shieldedAddress.encoded, r.trust.networkNonce)
    val receipt = TxResult("journaled-helper", 19)
    val asset = AssetId("uclair")
    val notes = InMemoryClairveilNoteStore()
    val storage = ClairveilStorage(notes, ClairveilReservationIndex(InMemoryClairveilNoteReservationStore(), ByteArray(32) { 3 })) { PrivacySubmissionObserver.untracked }
    val amount = f.inputs.first().note.amount
    val recipient = "0x" + "31".repeat(20)
    val expiry = f.prepared.intent.expiresAtUnix
    val primary = row(f.inputs.first().note, 19)
    val change = note(0, 501, 19)
    val parents = listOf(note(4, 502, 5), note(7, 503, 7))
    val effects = ClairveilHelperEffects(scope, asset, parents.map { requireNotNull(it.nullifier) }, listOf(primary.commitment, change.commitment))
    var fork = 1
    var beforeSend: () -> Unit = {}
    var broadcasts = 0
    val api: ClairveilPrivacyReadApi = object : ClairveilPrivacyReadApi by f.api, PinnedRuntimeQueries by r.api {
        override suspend fun blockId(height: Long?) = PrivacyBlockId(r.chain, height ?: 20, Bytes32.from(ByteArray(32) { fork.toByte() }))
    }
    val wallet = reopen()
    fun reopen(queries: ClairveilPrivacyReadApi = api): ClairveilWallet = ClairveilWallet(
        r.trust, queries, f.material, storage, f.proving, { io.clairveil.core.encoding.Hex.decode(it) }, { error("Unexpected funding signature") },
        {
            ClairveilV2Submitter { _, observer ->
                beforeSend()
                observer.beforeBroadcast(byteArrayOf(8), "test-hash")
                broadcasts++
                error("Unexpected broadcast")
            }
        }, { 100 }
    )

    fun row(note: ClairveilNote, height: Long): StoredNote {
        val sourced = note.withMetadata(origin = NoteSource(height, "scan-event-$height"))
        val id = sourced.verifiedIdentity()
        return StoredNote(r.chain, id.commitment, sourced, nullifier = id.nullifier)
    }

    fun note(value: Long, salt: Long, height: Long): StoredNote = row(
        ClairveilCore().createNote(asset, BaseUnits.of(value), f.material.shieldedAddress).copy(randomness = BigInteger.valueOf(salt)),
        height
    )

    suspend fun seed(outputs: Boolean = true) {
        require(f.kind == AuditKind.WITHDRAW)
        r.scanOverride = r.emptyPage(PrivacyScanCursorV1(r.chain))
        notes.bindScope(scope)
        notes.upsert(parents + if (outputs) listOf(primary, change) else emptyList())
        r.spent = effects.inputs.map { it.toHex() }.toSet()
    }

    suspend fun prepare(on: ClairveilWallet) = on.prepareWithdrawStep(asset, amount, recipient, expiry)

    fun requests(): Pair<Int, List<Set<String>>> {
        val scan = r.calls.count { it.first.endsWith("/privacy_scan") }
        val batches = r.calls.filter { it.first.endsWith("/nullifiers") }.map { request ->
            JSONObject(requireNotNull(request.third)).getJSONArray("nullifiers").let { ids -> List(ids.length()) { ids.getString(it) }.toSet() }
        }
        return scan to batches
    }
}
