package io.clairveil.sample

import io.clairveil.sample.wallet.SampleProfile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class SampleProfileTest {
    @Test fun changingProverOriginsNeverForwardsTheOldBearerToken() {
        val profile = JSONObject("""{"endpoints":{"rest":"https://rest.example","prover":"https://first.example"},"prover_token":"old-only"}""")
        fun updated(prover: String) = JSONObject(SampleProfile.withEndpoints(profile, "https://node.example", prover).decodeToString())
        assertEquals("old-only", updated("https://first.example/").getString("prover_token"))
        assertFalse(updated("https://second.example").has("prover_token"))
        assertFalse(updated("https://first.example:8443").has("prover_token"))
        assertThrows(IllegalArgumentException::class.java) { updated("https://first.example@second.example") }
        assertEquals("old-only", profile.getString("prover_token"))
    }
}
