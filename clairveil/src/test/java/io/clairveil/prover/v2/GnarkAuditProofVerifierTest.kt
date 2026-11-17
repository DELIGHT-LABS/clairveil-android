package io.clairveil.prover.v2

import io.clairveil.prover.v2.gnark.GnarkAuditProofVerifier
import io.clairveil.support.RealProofFixture
import io.clairveil.testing.RealAuditProofVectors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GnarkAuditProofVerifierTest {
    private fun vectors(): RealAuditProofVectors = RealAuditProofVectors(
        requireNotNull(javaClass.getResourceAsStream("/conformance/privacy_groth16_v2_go_v0_6_1.json")).bufferedReader().use { it.readText() }
    )

    @Test
    fun actualProofsForAllFourTaggedCircuitsPassThroughTheRealJniBackend(): Unit = runBlocking {
        vectors().valid(GnarkAuditProofVerifier())
    }

    @Test
    fun changingEachOfThe23PublicInputsRejectsEveryActualProof(): Unit = runBlocking {
        vectors().changedPublicInputs(GnarkAuditProofVerifier())
    }

    @Test
    fun wrongKeysAndValidButUnrelatedCurvePointsFailActualPairingVerification(): Unit = runBlocking {
        vectors().differentKeysAndOnCurvePoints(GnarkAuditProofVerifier())
    }

    @Test
    fun malformedAndFramingOnlyFixturesNeverBecomeVerifiedProofs(): Unit = runBlocking {
        vectors().malformedFrames(GnarkAuditProofVerifier())
    }

    @Test
    fun defaultSessionVerifiesRealProofsWithActualPinnedArtifactsWithoutAnInjectedVerifier(): Unit = runBlocking {
        val f = RealProofFixture()
        for (c in f.vectors.cases) {
            val prepared = f.prepared(c)
            assertArrayEquals(f.vectors.public(c), GnarkAuditWitness.publicWitnessBytes(prepared.publicInputs))
            val verified = f.session(c).prove(prepared)
            verified.requireFresh(f.snapshots.load(), 100)
            assertArrayEquals(f.vectors.proof(c), verified.proof)
            assertThrows(Exception::class.java) { prepared.exportWitnessScalar() }
        }
    }

    @Test
    fun defaultSessionRejectsARealProofForDifferentPublicInputsEvenWhenTheServerEchoesCorrectMetadata(): Unit = runBlocking {
        val f = RealProofFixture()
        val c = f.vectors.cases[0]
        val prepared = f.prepared(c)
        assertThrows(Exception::class.java) { runBlocking { f.session(c, f.vectors.proof(f.vectors.cases[1])).prove(prepared) } }
        assertThrows(Exception::class.java) { prepared.exportWitnessScalar() }
    }

    @Test
    fun concurrentNativeCallsDoNotMutateInputsAndCancellationCannotReturnSuccess(): Unit = runBlocking {
        val vectors = vectors()
        val c = vectors.cases[0]
        val key = vectors.key(c)
        val public = vectors.public(c)
        val proof = vectors.proof(c)
        val original = listOf(key.copyOf(), public.copyOf(), proof.copyOf())
        val verifier = GnarkAuditProofVerifier()
        List(16) { async { assertTrue(verifier.verify(vectors.circuit(c), key, public, proof)) } }.awaitAll()
        assertArrayEquals(original[0], key)
        assertArrayEquals(original[1], public)
        assertArrayEquals(original[2], proof)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                withContext(Job().apply { cancel() }) { verifier.verify(vectors.circuit(c), key, public, proof) }
            }
        }
    }
}
