package io.clairveil.reservation

import io.clairveil.core.proof.v2.AuditProofSnapshot
import io.clairveil.core.types.Bytes32
import io.clairveil.support.V2ProofFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AuditReservationBindingTest {
    @Test
    fun publicMetadataRoundTripsAndRejectsExpiredRotatedOrDifferentArtifactNamespaces(): Unit = runBlocking {
        val f = V2ProofFixture()
        val snapshot = f.snapshot()
        val binding = AuditReservationBinding.from(snapshot, 200)
        assertEquals(binding, AuditReservationBinding.fromMetadata(binding.metadata()))
        assertTrue(binding.validFor(snapshot, 100))
        assertFalse(binding.validFor(snapshot, 200))
        assertFalse(binding.validFor(AuditProofSnapshot(snapshot.runtime, Bytes32.from(ByteArray(32) { 9 })), 100))
        f.runtime.recordIndex = 1
        assertFalse(binding.validFor(f.snapshot(), 100))
        f.runtime.recordIndex = 2
        val max = AuditReservationBinding.from(f.snapshot(), 200)
        assertEquals("18446744073709551615", max.metadata()["audit_epoch"])
        assertEquals(max, AuditReservationBinding.fromMetadata(max.metadata()))
    }

    @Test
    fun malformedMissingZeroAndNoncanonicalSavedMetadataIsNeverReusable(): Unit = runBlocking {
        val binding = AuditReservationBinding.from(V2ProofFixture().snapshot(), 200)
        val cases = listOf(
            binding.metadata() - "audit_key_id",
            binding.metadata() + ("audit_key_id" to "0".repeat(64)),
            binding.metadata() + ("audit_epoch" to "01"),
            binding.metadata() + ("audit_epoch" to "18446744073709551616"),
            binding.metadata() + ("audit_expires_at_unix" to "18446744073709551615"),
            binding.metadata() + ("audit_network_id" to "0x" + binding.networkId.toHex())
        )
        cases.forEach { assertThrows(Exception::class.java) { AuditReservationBinding.fromMetadata(it) } }
    }
}
