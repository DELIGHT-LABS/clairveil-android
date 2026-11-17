package io.clairveil.core

import io.clairveil.core.account.RootSeed
import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.types.Bytes32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretMaterialTest {
    @Test
    fun hkdfCleanupPreservesRfc5869KnownAnswer() {
        val hex = io.clairveil.core.encoding.Hex
        val result = CryptoPrimitives.hkdfSha256(ByteArray(22) { 0x0b }, hex.decode("000102030405060708090a0b0c"), hex.decode("f0f1f2f3f4f5f6f7f8f9"), 42)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865", hex.encode(result))
    }

    @Test
    fun secretBuffersOwnTheirBytesRedactLogsAndRejectUseAfterClose() {
        val original = ByteArray(32) { 9 }
        val secret = SecretBytes32.from(original)
        original.fill(0)
        assertEquals("SecretBytes32(<redacted>)", secret.toString())
        val copy = secret.exportBytes()
        assertTrue(copy.all { it == 9.toByte() })
        copy.fill(0)
        assertTrue(secret.exportBytes().all { it == 9.toByte() })
        secret.close(); secret.close()
        assertThrows(IllegalStateException::class.java) { secret.exportBytes() }
        assertThrows(Exception::class.java) { SecretBytes32.from(ByteArray(31)) }
    }

    @Test
    fun scopedTemporaryBytesAreWipedEvenWhenTheConsumerThrows() {
        val secret = SecretBytes32.from(ByteArray(32) { 9 })
        var escaped: ByteArray? = null
        assertThrows(IllegalStateException::class.java) {
            secret.useBytes { escaped = it; error("consumer failed") }
        }
        assertTrue(escaped!!.all { it == 0.toByte() })
        assertTrue(secret.exportBytes().all { it == 9.toByte() })
        secret.close()
    }

    @Test
    fun publicAddressNeverCarriesSeedAndCopiedMaterialHasAnIndependentLifecycle() {
        val seed = RootSeed.fromBytes(ByteArray(32) { 7 })
        val material = ClairveilCore().derivePrivacyMaterial(seed)
        val copy = material.copy()
        assertFalse(ShieldedAddress::class.java.declaredFields.any { it.name.contains("seed", ignoreCase = true) })
        assertEquals("PrivacyMaterial(<redacted>)", material.toString())
        assertNotEquals(Bytes32.from(CryptoPrimitives.sha256(ByteArray(32) { 7 })), material.rootFingerprint)
        seed.close(); material.close()
        assertThrows(IllegalStateException::class.java) { seed.toByteArray() }
        assertThrows(IllegalStateException::class.java) { material.rootSeed.exportBytes() }
        assertTrue(copy.rootSeed.exportBytes().all { it == 7.toByte() })
        assertThrows(IllegalStateException::class.java) { copy.copy(disclosureKey = material.disclosureKey) }
        assertEquals(32, copy.viewKey.exportBytes().size)
        copy.close()
    }

    @Test
    fun depositEncryptionRequiresExplicitMatchingMaterialAndRejectsZeroSeedDefaults() {
        val core = ClairveilCore()
        val owner = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 1 }))
        val other = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 2 }))
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(4), owner.shieldedAddress)
        assertThrows(Exception::class.java) { io.clairveil.core.note.v2.V2NoteCipher().encryptDeposit(note, other) }
        assertNotNull(io.clairveil.core.note.v2.V2NoteCipher().decrypt(io.clairveil.core.note.v2.V2NoteCipher().encryptDeposit(note, owner).envelope, owner))
        assertThrows(Exception::class.java) { RootSeed.fromBytes(ByteArray(16)) }
        assertThrows(Exception::class.java) { RootSeed.random(64) }
        owner.close(); other.close()
    }
}
