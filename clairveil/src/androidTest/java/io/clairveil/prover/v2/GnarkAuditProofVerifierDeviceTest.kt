package io.clairveil.prover.v2

import androidx.test.platform.app.InstrumentationRegistry
import io.clairveil.prover.v2.gnark.GnarkAuditProofVerifier
import io.clairveil.testing.RealAuditProofVectors
import kotlinx.coroutines.runBlocking
import org.junit.Test

class GnarkAuditProofVerifierDeviceTest {
    private fun vectors(): RealAuditProofVectors {
        val context = InstrumentationRegistry.getInstrumentation().context
        return RealAuditProofVectors(context.assets.open("privacy_groth16_v2_go_v0_6_1.json").bufferedReader().use { it.readText() })
    }

    @Test
    fun actualAndroidLibraryVerifiesAllFourRealProofs(): Unit = runBlocking {
        vectors().valid(GnarkAuditProofVerifier())
    }

    @Test
    fun everyChangedPublicInputIsRejectedOnAndroid(): Unit = runBlocking {
        vectors().changedPublicInputs(GnarkAuditProofVerifier())
    }

    @Test
    fun wrongCircuitKeysAndOnCurveTamperingAreRejectedOnAndroid(): Unit = runBlocking {
        vectors().differentKeysAndOnCurvePoints(GnarkAuditProofVerifier())
    }

    @Test
    fun malformedFramesAndFakeInfinityProofsAreRejectedOnAndroid(): Unit = runBlocking {
        vectors().malformedFrames(GnarkAuditProofVerifier())
    }
}
