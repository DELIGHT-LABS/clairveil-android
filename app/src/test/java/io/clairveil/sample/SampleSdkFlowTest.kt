package io.clairveil.sample

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher
import org.junit.Assert.assertEquals
import org.junit.Test

class SampleSdkFlowTest {
    @Test
    fun appCanUseClairveilModule() {
        val core = ClairveilCore()
        RootSeed.fromBytes(ByteArray(32) { it.toByte() }).use { seed ->
            core.derivePrivacyMaterial(seed, "clairs", "sample-test").use { material ->
                val note = core.createNote(AssetId("uclair"), BaseUnits.of(1_000_000), material.shieldedAddress)
                val cipher = V2NoteCipher()
                val envelope = cipher.encryptDeposit(note, material).envelope
                val decrypted = requireNotNull(cipher.decrypt(envelope, material))
                assertEquals(core.noteCommitment(note), core.noteCommitment(decrypted))
            }
        }
    }
}
