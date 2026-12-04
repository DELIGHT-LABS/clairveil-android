package io.clairveil.core.v2

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.account.RootSeed
import io.clairveil.core.account.ShieldedAddress
import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.CryptoPrimitives
import io.clairveil.core.crypto.EdwardsPoint
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureCodec
import io.clairveil.core.disclosure.v2.V2DisclosurePlaintext
import io.clairveil.core.disclosure.v2.V2DisclosurePlane
import io.clairveil.core.disclosure.v2.V2DisclosureService
import io.clairveil.core.encoding.Hex
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.note.v2.V2NoteRecovery
import io.clairveil.core.transaction.v2.V2OutputBuilder
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.transaction.v2.V2OutputEffects
import io.clairveil.core.types.Bytes32
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class V2NoteAndDisclosureTest {
    private val core = ClairveilCore()
    private fun fixture(): JSONObject = JSONObject(
        requireNotNull(
            javaClass.getResourceAsStream(
                "/conformance/privacy_fixed_v2_go_v0_6_1.json"
            )
        ).bufferedReader().use { it.readText() }
    )
    private fun owner(): PrivacyMaterial = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { it.toByte() }))
    private fun fixedOwner(note: io.clairveil.core.note.ClairveilNote): PrivacyMaterial = owner().copy(
        shieldedAddress = note.recipient,
        viewKey = SecretBytes32.from(V2Encoding.field(BigInteger.valueOf(19)))
    )

    @Test
    fun allGoNoteVectorsPreserveCommitmentNullifierAndUint128() {
        val json = fixture()
        assertEquals("fad307abddd0daa1c880f2e423668f5c58a0e578", json.getString("commit"))
        val vectors = json.getJSONArray("vectors")
        for (index in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(index)
            val raw = Hex.decode(vector.getString("note_hex"))
            val note = V2NoteCodec.decode(raw, AssetId("uclair"))
            assertEquals(vector.getString("amount"), note.amount.value.toString())
            assertArrayEquals(raw, V2NoteCodec.encode(note))
            assertEquals(vector.getString("commitment"), core.noteCommitment(note).toHex())
            assertEquals(vector.getString("nullifier"), V2Encoding.noteNullifier(note).toHex())
            assertEquals(vector.getString("note_sha256"), Hex.encode(CryptoPrimitives.sha256(raw)))
            if (index == 0) assertEquals("11a47d03cb2ab0cc28ca7017dc06122fc73cefc6d0d157051f2c37fb622a17e3", vector.getString("note_sha256"))
            val material = fixedOwner(note)
            val cipher = V2NoteCipher()
            val deposit = V2NoteRecovery(V2EncryptedEnvelope.decode(Hex.decode(vector.getString("deposit_hex")), V2EnvelopeKind.DEPOSIT_NOTE))
            val transfer = V2NoteRecovery(V2EncryptedEnvelope.decode(Hex.decode(vector.getString("transfer_hex")), V2EnvelopeKind.TRANSFER_NOTE), Hex.decode(vector.getString("view_tag_hex")))
            assertArrayEquals(raw, V2NoteCodec.encode(requireNotNull(cipher.recover(deposit, material, core.noteCommitment(note), 0))))
            assertArrayEquals(raw, V2NoteCodec.encode(requireNotNull(cipher.recover(transfer, material, core.noteCommitment(note), 0))))
            assertNull(cipher.recover(transfer, material, core.noteCommitment(note), 1))
            assertNull(cipher.recover(transfer, owner(), core.noteCommitment(note), 0))
            val effect = V2OutputEffect(core.noteCommitment(note), deposit.envelope.toByteArray())
            assertEquals(vector.getString("deposit_aux_hex"), Hex.encode(V2OutputEffects.encodeAux(AuditKind.DEPOSIT, listOf(effect))))
            assertEquals(vector.getString("deposit_aux_digest"), V2OutputEffects.auxDigest(AuditKind.DEPOSIT, listOf(effect)).toHex())
        }
    }

    @Test
    fun everyDisclosurePolicyMatchesGoPlaintextBothDigestsAndEncryptedPayloads() {
        val vectors = fixture().getJSONArray("vectors")
        for (index in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(index)
            val cases = vector.getJSONArray("disclosures")
            for (i in 0 until cases.length()) {
                val case = cases.getJSONObject(i)
                val plainBytes = Hex.decode(case.getString("plain_hex"))
                val plain = V2DisclosureCodec.decode(plainBytes)
                assertArrayEquals(plainBytes, V2DisclosureCodec.encode(plain))
                val transferDigest = V2DisclosureCodec.digest(plain)
                assertEquals(case.getString("transfer_digest"), transferDigest.toHex())
                assertEquals(case.getString("batch_digest"), V2DisclosureCodec.digest(plain, AuditKind.BATCH_TRANSFER).toHex())
                assertNotEquals(transferDigest, V2DisclosureCodec.digest(plain, AuditKind.BATCH_TRANSFER))
                val encrypted = Hex.decode(case.getString("encrypted_hex"))
                val key = SecretBytes32.from(V2Encoding.field(BigInteger.valueOf(19)))
                val decoded = if (plain.plane == V2DisclosurePlane.FULL) {
                    V2DisclosureService.decodeSelfView(encrypted, transferDigest, plain.commitment, 0, key)
                } else {
                    V2DisclosureService.decodeUser(encrypted, UserDisclosureMode.RECIPIENT_ENCRYPTED, transferDigest, plain.commitment, 0, key)
                }
                assertArrayEquals(plainBytes, V2DisclosureCodec.encode(decoded))
                assertEquals("V2DisclosurePlaintext(<redacted>)", plain.toString())
                assertThrows(Exception::class.java) { V2DisclosureService.decodeUser(encrypted, UserDisclosureMode.RECIPIENT_ENCRYPTED, transferDigest, plain.commitment, 1, key) }
            }
        }
    }

    @Test
    fun strictV2RejectsLegacyPaddingMalformedUtf8AndWrongMetadata() {
        val material = owner()
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(123), material.shieldedAddress, "x")
        val valid = V2NoteCodec.encode(note)
        assertThrows(Exception::class.java) { V2NoteCodec.decode(ByteArray(350)) }
        assertThrows(Exception::class.java) { V2NoteCodec.decode(valid + 0) }
        for (offset in listOf(0, 17, 18, 19, valid.lastIndex)) {
            val changed = valid.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            assertThrows(Exception::class.java) { V2NoteCodec.decode(changed) }
        }
        assertThrows(Exception::class.java) { V2NoteCodec.decode(valid.copyOf().also { it[230] = 0xff.toByte() }) }
        assertThrows(Exception::class.java) { V2NoteCodec.encode(note.copy(memo = "\uD800")) }
        assertThrows(Exception::class.java) { V2NoteCodec.encode(note.copy(memo = "a".repeat(129))) }
        assertEquals(358, V2NoteCodec.encode(note.copy(memo = "a".repeat(128))).size)
        assertThrows(Exception::class.java) { V2NoteCodec.decode(valid, AssetId("different")) }
        assertThrows(Exception::class.java) { V2NoteCodec.encode(note.copy(randomness = BigInteger.valueOf(-1))) }
    }

    @Test
    fun noteCoordinatesAndCompressedKeysMustMatchAValidatedAddress() {
        owner().use { material ->
            val address = material.shieldedAddress
            val spend = requireNotNull(address.spendPublicKey)
            val view = requireNotNull(address.viewPublicKey)
            val note = core.createNote(AssetId("uclair"), BaseUnits.of(123), address)
            V2NoteCodec.encode(note)

            for (key in listOf(spend.copy(x = spend.x + V2Encoding.modulus), spend.copy(compressed = view.compressed))) {
                val forged = ShieldedAddress(
                    address.prefix,
                    address.version,
                    address.encryptionPublicKey,
                    address.spendTag,
                    address.viewTag,
                    address.encoded,
                    key,
                    view
                )
                assertThrows(IllegalArgumentException::class.java) { V2NoteCodec.encode(note.copy(recipient = forged)) }
            }
            val smallOrder = ShieldedAddressCodec.encode(
                address.prefix,
                EdwardsPoint(BigInteger.ZERO, V2Encoding.modulus - BigInteger.ONE),
                EdwardsPoint(view.x, view.y)
            )
            val rejection = assertThrows(ClairveilException::class.java) { V2NoteCodec.encode(note.copy(recipient = smallOrder)) }
            assertEquals(ClairveilErrorCode.INVALID_ADDRESS, rejection.code)
        }
    }

    @Test
    fun outputBuilderKeepsChangePrivateAndSeparatesDisclosureBlindings() {
        val material = owner()
        val note = core.createNote(AssetId("uclair"), BaseUnits(Amount128.MAX_VALUE), material.shieldedAddress)
        val builder = V2OutputBuilder()
        builder.prepare(AuditKind.DEPOSIT, note, material, 0).use {
            assertEquals(406, it.effect.ciphertext.size)
            assertTrue(it.effect.selfViewDisclosurePayload.isEmpty())
            assertNull(it.effect.selfFullDisclosureDigest)
        }
        val recipient = builder.prepare(
            AuditKind.TRANSFER,
            note,
            material,
            0,
            TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.fromWireValue(7))
        )
        recipient.use {
            assertEquals(438, it.effect.ciphertext.size)
            assertEquals(400, it.effect.userDisclosurePayload.size)
            assertEquals(480, it.effect.selfViewDisclosurePayload.size)
            val (user, full) = it.exportDisclosureBlindings()
            assertNotEquals(user, full)
            assertNotEquals(note.randomness, BigInteger(1, user.toByteArray()))
            assertNotEquals(note.randomness, BigInteger(1, full.toByteArray()))
            val decrypted = V2DisclosureService.decodeSelfView(it.effect.selfViewDisclosurePayload, requireNotNull(it.effect.selfFullDisclosureDigest), it.effect.commitment, 0, material.disclosureKey)
            assertEquals(Amount128.MAX_VALUE, decrypted.amount.value)
            val otherNote = note.copy(randomness = note.randomness + BigInteger.ONE)
            builder.prepare(AuditKind.TRANSFER, otherNote, material, 1).use { change ->
                assertNull(change.effect.selfFullDisclosureDigest)
                assertTrue(change.effect.selfViewDisclosurePayload.isEmpty())
                V2OutputEffects.encodeAux(AuditKind.TRANSFER, listOf(it.effect, change.effect))
            }
            val raw = it.effect.ciphertext
            raw.fill(0)
            assertEquals(438, V2EncryptedEnvelope.decode(it.effect.ciphertext, V2EnvelopeKind.TRANSFER_NOTE).toByteArray().size)
        }
        assertThrows(IllegalStateException::class.java) { recipient.exportDisclosureBlindings() }
        assertThrows(Exception::class.java) { builder.prepare(AuditKind.TRANSFER, note, material, 1, TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.fromWireValue(1))) }
    }

    @Test
    fun batchFullDisclosureDigestMatchesWithOrWithoutASelfViewEnvelope() {
        owner().use { material ->
            val address = material.shieldedAddress
            val note = core.createNote(AssetId("uclair"), BaseUnits.of(123), address)
            val commitment = core.noteCommitment(note)
            val kind = AuditKind.BATCH_TRANSFER
            for (includeSelfView in listOf(true, false)) {
                V2OutputBuilder().prepare(kind, note, material, 3, includeSelfView = includeSelfView).use { prepared ->
                    val effect = prepared.effect
                    assertEquals(commitment, effect.commitment)
                    val expected = V2DisclosurePlaintext(
                        V2DisclosurePlane.FULL, 3, V2DisclosurePlaintext.FULL_MARKER, commitment,
                        Amount128.fromBaseUnits(note.amount), Bytes32.from(V2Encoding.field(note.assetField)),
                        address.spendPublicKey, address.viewPublicKey, address.spendPublicKey, address.viewPublicKey,
                        prepared.exportDisclosureBlindings().second
                    )
                    val digest = V2DisclosureCodec.digest(expected, kind)
                    assertEquals(digest, effect.selfFullDisclosureDigest)
                    if (includeSelfView) {
                        val decoded = V2DisclosureService.decodeSelfView(effect.selfViewDisclosurePayload, digest, commitment, 3, material.disclosureKey, kind)
                        assertArrayEquals(V2DisclosureCodec.encode(expected), V2DisclosureCodec.encode(decoded))
                    } else {
                        assertTrue(effect.selfViewDisclosurePayload.isEmpty())
                    }
                }
            }
        }
    }

    @Test
    fun jvmEncryptionRoundTripsAndFailsClosedOnTamperedCiphertext() {
        val material = owner()
        val note = core.createNote(AssetId("uclair"), BaseUnits(Amount128.MAX_VALUE), material.shieldedAddress)
        val cipher = V2NoteCipher()
        val deposit = cipher.encryptDeposit(note, material)
        val transfer = cipher.encryptTransfer(note, 2)
        for ((recovery, index) in listOf(deposit to 0, transfer to 2)) {
            assertNotNull(cipher.recover(recovery, material, core.noteCommitment(note), index))
            val damaged = recovery.envelope.toByteArray().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            assertNull(cipher.recover(V2NoteRecovery(V2EncryptedEnvelope.decode(damaged, recovery.envelope.kind), recovery.viewTag), material, core.noteCommitment(note), index))
            assertNull(cipher.recover(recovery, material, Bytes32.from(ByteArray(32)), index))
        }
        assertThrows(Exception::class.java) { V2EncryptedEnvelope.decode(deposit.envelope.toByteArray(), V2EnvelopeKind.TRANSFER_NOTE) }
    }
}
