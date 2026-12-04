package io.clairveil.sample

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.types.Bytes32
import io.clairveil.sample.data.SampleDatabase
import io.clairveil.sample.data.SampleJournal
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.wallet.ClairveilHelperEffects
import io.clairveil.wallet.ClairveilHelperEffectsCodec
import io.clairveil.wallet.ClairveilHelperOutput
import io.clairveil.wallet.ClairveilTransactionAction
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SampleJournalTest {
    @Test fun codecEvidenceSurvivesReopenAndHistoryHidesBothFormats(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "test-${UUID.randomUUID()}.db"
        val namespace = "sample-journal"
        val scope = PrivacyNoteScope("test-chain", "privacy", "private-address", networkDigest = Bytes32.from(ByteArray(32) { 1 }))
        val output = Bytes32.from(ByteArray(32) { 2 })
        val kind = V2EnvelopeKind.DEPOSIT_NOTE
        val frame = V2EncryptedEnvelope.wrap(kind, ByteArray(kind.ciphertextSize)).toByteArray()
        val effects = ClairveilHelperEffects(
            scope,
            AssetId("test-asset"),
            emptyList(),
            listOf(output),
            listOf(ClairveilHelperOutput(output, frame, byteArrayOf()))
        )
        val legacy = JSONObject().put("chain_id", scope.chainId).put("shielded_address", scope.shieldedAddress)
        try {
            SampleDatabase(context, name).use { db ->
                db.update(namespace) { state ->
                    state.put("legacy", JSONObject().put("created", 1).put("helper_effects", legacy))
                    state.put(
                        "new",
                        JSONObject().put("created", 2).put("hash", "").put("status", "proof_ready")
                            .put("action", ClairveilTransactionAction.CREATE_ZERO_NOTE.name)
                    )
                }
                SampleJournal(db, namespace).recordHelperEffects("new", effects)
            }
            SampleDatabase(context, name).use { db ->
                db.read(namespace) { state ->
                    val original = state.getJSONObject("legacy").getJSONObject("helper_effects")
                    assertEquals(legacy.keys().asSequence().toSet(), original.keys().asSequence().toSet())
                    for (key in legacy.keys()) assertEquals(legacy.get(key), original.get(key))
                    val encoded = Hex.decode(state.getJSONObject("new").getString("helper_effects"))
                    assertArrayEquals(ClairveilHelperEffectsCodec.encode(effects), encoded)
                    assertEquals(scope, ClairveilHelperEffectsCodec.decode(encoded).scope)
                }
                val rows = SampleJournal(db, namespace).list()
                assertEquals(2, rows.size)
                for (row in rows) assertFalse(row.has("helper_effects"))
            }
        } finally { context.deleteDatabase(name) }
    }
}
