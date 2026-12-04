package io.clairveil.core.v2

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.audit.v2.AuditPlaintext
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureCodec
import io.clairveil.core.disclosure.v2.V2DisclosureService
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.encoding.v2.V2EncryptedEnvelope
import io.clairveil.core.encoding.v2.V2EnvelopeKind
import io.clairveil.core.transaction.v2.V2OutputBuilder
import io.clairveil.core.transaction.v2.V2OutputEffects
import io.clairveil.core.types.Bytes32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class V2BoundaryValidationTest {
    private val core = ClairveilCore()
    private val owner = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 3 }))
    private fun note(amount: Long) = core.createNote(AssetId("uclair"), BaseUnits.of(amount), owner.shieldedAddress)

    @Test
    fun mandatoryAuditLayoutUsesInputCommitmentsNotWithdrawAmountsAndPadsBatch() {
        val first = note(3)
        val second = note(4)
        val out = note(7)
        val zero = note(0)
        AuditPlaintext.fromNotes(AuditKind.DEPOSIT, emptyList(), listOf(out)).use {
            assertEquals(6, it.exportFields().size)
            assertEquals(out.assetField, BigInteger(1, it.exportFields()[0].toByteArray()))
            assertEquals(BigInteger.valueOf(7), BigInteger(1, it.exportFields()[1].toByteArray()))
        }
        AuditPlaintext.fromNotes(AuditKind.WITHDRAW, listOf(out), emptyList()).use {
            assertEquals(listOf(Bytes32.from(V2Encoding.field(out.assetField)), core.noteCommitment(out)), it.exportFields())
        }
        AuditPlaintext.fromNotes(AuditKind.TRANSFER, listOf(first, second), listOf(out, zero)).use {
            assertEquals(13, it.exportFields().size)
            assertEquals(core.noteCommitment(first), it.exportFields()[1])
            assertEquals(core.noteCommitment(second), it.exportFields()[2])
        }
        AuditPlaintext.fromNotes(AuditKind.BATCH_TRANSFER, listOf(first, second), listOf(out)).use {
            val fields = it.exportFields()
            assertEquals(177, fields.size)
            assertEquals(listOf(core.noteCommitment(first), core.noteCommitment(second)), fields.subList(1, 3))
            assertEquals(Bytes32.from(ByteArray(32)), fields[16])
            assertEquals(BigInteger.valueOf(7), BigInteger(1, fields[17].toByteArray()))
            assertEquals(Bytes32.from(ByteArray(32)), fields.last())
        }
    }

    @Test
    fun auditNoteHelperRejectsDuplicatesOwnershipConservationAndTotalOverflow() {
        val n = note(3)
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.TRANSFER, listOf(n, n), listOf(note(6), note(0))) }
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.TRANSFER, listOf(n, note(2)), listOf(note(6), note(0))) }
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.WITHDRAW, listOf(note(0)), emptyList()) }
        val maximum = note(1).copy(amount = BaseUnits(Amount128.MAX_VALUE))
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.BATCH_TRANSFER, listOf(maximum, n), listOf(maximum, n)) }
        val other = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { 4 }))
        val foreign = core.createNote(AssetId("uclair"), BaseUnits.of(2), other.shieldedAddress)
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.TRANSFER, listOf(n, foreign), listOf(note(5), note(0))) }
        assertThrows(Exception::class.java) { AuditPlaintext.fromNotes(AuditKind.TRANSFER, listOf(n, note(2)), listOf(note(3), foreign)) }
    }

    @Test
    fun allEnvelopeKindsRequireExplicitVersionKindFlagsAndExactLength() {
        for (kind in V2EnvelopeKind.entries) {
            val source = ByteArray(kind.ciphertextSize) { 7 }
            val frame = V2EncryptedEnvelope.wrap(kind, source)
            source.fill(0)
            assertEquals(7.toByte(), frame.ciphertext()[0])
            val raw = frame.toByteArray()
            frame.ciphertext().fill(0)
            assertArrayEquals(raw, V2EncryptedEnvelope.decode(raw, kind).toByteArray())
            for (offset in listOf(0, 17, 18, 19)) {
                val bad = raw.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
                assertThrows(Exception::class.java) { V2EncryptedEnvelope.decode(bad, kind) }
            }
            assertThrows(Exception::class.java) { V2EncryptedEnvelope.decode(raw + 0, kind) }
            assertThrows(Exception::class.java) { V2EncryptedEnvelope.decode(raw.copyOf(raw.size - 1), kind) }
        }
    }

    @Test
    fun encryptedBatchDisclosuresUseBatchDigestAndSelfViewIsOptional() {
        val builder = V2OutputBuilder()
        for (policy in 1..7) {
            builder.prepare(
                AuditKind.BATCH_TRANSFER,
                note(5),
                owner,
                0,
                TransferDisclosureOptions.recipientEncrypted(TransferDisclosurePolicy.fromWireValue(policy), requireNotNull(owner.disclosurePublicKey).compressed.toByteArray()),
                false
            ).use {
                val effect = it.effect
                assertEquals(0, effect.selfViewDisclosurePayload.size)
                val plain = V2DisclosureService.decodeUser(
                    effect.userDisclosurePayload,
                    effect.userDisclosureMode,
                    requireNotNull(effect.userDisclosureDigest),
                    effect.commitment,
                    0,
                    owner.disclosureKey,
                    AuditKind.BATCH_TRANSFER
                )
                assertEquals(policy.toLong(), plain.policy)
                assertNotEquals(effect.userDisclosureDigest, V2DisclosureCodec.digest(plain, AuditKind.TRANSFER))
                assertThrows(Exception::class.java) {
                    V2DisclosureService.decodeUser(
                        effect.userDisclosurePayload,
                        effect.userDisclosureMode,
                        effect.userDisclosureDigest,
                        effect.commitment,
                        0,
                        owner.disclosureKey,
                        AuditKind.TRANSFER
                    )
                }
                V2OutputEffects.encodeAux(AuditKind.BATCH_TRANSFER, listOf(effect))
            }
        }
    }

    @Test
    fun disclosureSentinelsAndOutputMetadataRejectTampering() {
        V2OutputBuilder().prepare(
            AuditKind.TRANSFER,
            note(5),
            owner,
            0,
            TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.fromWireValue(1))
        ).use {
            val effect = it.effect
            for (offset in listOf(0, 17, 18, 19, 27, 31, 119, 399)) {
                val raw = effect.userDisclosurePayload.also { b -> b[offset] = (b[offset].toInt() xor 1).toByte() }
                assertThrows(Exception::class.java) {
                    V2DisclosureService.decodeUser(
                        raw,
                        UserDisclosureMode.PUBLIC,
                        requireNotNull(effect.userDisclosureDigest),
                        effect.commitment,
                        0
                    )
                }
            }
            assertThrows(Exception::class.java) { effect.validate(AuditKind.TRANSFER, 1) }
            assertThrows(Exception::class.java) { V2OutputEffects.encodeAux(AuditKind.BATCH_TRANSFER, listOf(effect, effect)) }
        }
        V2OutputBuilder().prepare(AuditKind.BATCH_TRANSFER, note(1), owner, 0, includeSelfView = false).use {
            assertNull(it.effect.userDisclosureDigest)
            assertEquals(0, it.effect.userDisclosurePayload.size)
            assertThrows(Exception::class.java) { V2OutputEffects.encodeAux(AuditKind.DEPOSIT, listOf(it.effect)) }
        }
    }
}
