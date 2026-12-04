package io.clairveil.storage

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.query.NullifierStatus
import io.clairveil.core.types.Bytes32
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteRestoreWorkloadTest {
    @Test
    fun restoreIntoANewStoreForEverySession() = runBlocking {
        val core = ClairveilCore()
        val owner = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 7 }))
        val scope = PrivacyNoteScope.auditV2("chain", "pool", owner.shieldedAddress.encoded, Bytes32.from(ByteArray(32) { 1 }))
        val asset = AssetId("utest")
        val rows = (1..5).map { index ->
            val note = core.createNote(asset, BaseUnits(index.toBigInteger()), owner.shieldedAddress).copy(randomness = index.toBigInteger())
            StoredNoteRecordCodec.encode(StoredNote(scope.chainId, core.noteCommitment(note), note, nullifier = core.nullifier(note)), scope)
        }
        repeat(4) { round ->
            val decoder = ScopedNoteRecordCodec(scope)
            val identities = mutableMapOf<Bytes32, io.clairveil.core.note.v2.V2NoteIdentity>()
            listOf(4, 4, 5, 5).forEachIndexed { step, count ->
                val start = System.nanoTime()
                val store = InMemoryClairveilNoteStore()
                store.bindScope(scope)
                val before = decoder.payloadDecodes
                val notes = rows.take(count).map { decoder.decode(it, scope) }
                assertEquals(listOf(4L, 0L, 1L, 0L)[step], decoder.payloadDecodes - before)
                store.commitScan(ClairveilNoteStoreScanCommit(scope.chainId, notes, scope = scope))
                store.setNullifierStatuses(
                    notes.mapIndexed { i, row ->
                        val nf = requireNotNull(row.nullifier)
                        if (step == 3 && i == 0) NullifierStatus.spent(nf) else NullifierStatus.verifiedUnspent(nf)
                    }
                )
                assertEquals(listOf(10, 10, 15, 14)[step].toBigInteger(), store.totalSpendable(asset).value)
                val micros = (System.nanoTime() - start) / 1000
                var newIdentities = 0
                for (row in store.listTracked()) {
                    val checked = row.note.verifiedIdentity()
                    val previous = identities.put(row.commitment, checked)
                    if (previous == null) newIdentities++ else org.junit.Assert.assertSame(previous, checked)
                }
                assertEquals(decoder.payloadDecodes - before, newIdentities.toLong())
                println("note-restore round=$round step=$step rows=$count micros=$micros decodes=${decoder.payloadDecodes - before} verified=$newIdentities")
            }
            decoder.close()
        }
    }
}
