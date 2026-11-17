package io.clairveil.sample

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.sample.wallet.SampleProfile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SampleSdkFlowTest {
    @Test fun changingProverOriginsNeverForwardsTheOldBearerToken() {
        val profile = JSONObject("""{"endpoints":{"rest":"https://rest.example","prover":"https://first.example"},"prover_token":"old-only"}""")
        fun updated(prover: String) = JSONObject(SampleProfile.withEndpoints(profile, "https://node.example", prover).decodeToString())
        assertEquals("old-only", updated("https://first.example/").getString("prover_token"))
        assertFalse(updated("https://second.example").has("prover_token"))
        assertFalse(updated("https://first.example:8443").has("prover_token"))
        assertThrows(IllegalArgumentException::class.java) { updated("https://first.example@second.example") }
        assertEquals("old-only", profile.getString("prover_token"))
    }

    @Test
    fun appCanUseClairveilModule() {
        val core = ClairveilCore()
        val material = core.derivePrivacyMaterial(
            rootSeed = RootSeed.fromBytes(ByteArray(32) { it.toByte() }),
            addressPrefix = "clairs",
            context = "sample-test"
        )
        val note = core.createNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(1_000_000),
            recipient = material.shieldedAddress
        )

        val encrypted = io.clairveil.core.note.v2.V2NoteCipher().encryptDeposit(note, material)
        val decrypted = io.clairveil.core.note.v2.V2NoteCipher().decrypt(encrypted.envelope, material)

        assertNotNull(decrypted)
        assertEquals(core.noteCommitment(note), core.noteCommitment(requireNotNull(decrypted)))
        material.close()
    }
}
