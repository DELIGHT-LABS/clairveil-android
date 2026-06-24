package io.clairveil.sample

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.ClairveilCore
import io.clairveil.core.RootSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SampleSdkFlowTest {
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

        val encrypted = core.encryptNote(note)
        val decrypted = core.decryptNote(encrypted, material)

        assertNotNull(decrypted)
        assertEquals(note, decrypted)
    }
}
