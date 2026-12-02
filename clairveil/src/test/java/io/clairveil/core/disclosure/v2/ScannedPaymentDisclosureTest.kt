package io.clairveil.core.disclosure.v2

import io.clairveil.core.ClairveilCore
import io.clairveil.core.account.RootSeed
import io.clairveil.core.amount.Amount128
import io.clairveil.core.disclosure.TransferDisclosureOptions
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.types.Bytes32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannedPaymentDisclosureTest {
    private fun checked(output: PrivacyScanOutputV2) = requireNotNull(ScannedPaymentDisclosure.from(output))

    @Test fun onlyExplicitPaymentModesBecomeHistoryDisclosure() {
        val output = PrivacyScanOutputV2(globalSequence = 8, height = 100, outputIndex = 0, eventType = "shielded_transfer")
        val publicOutput = output.copy(userPrivacyPolicy = 7, userDisclosureMode = "USER_DISCLOSURE_MODE_PUBLIC")
        val privateOutput = output.copy(userDisclosureMode = "USER_DISCLOSURE_MODE_NONE")
        assertEquals(UserDisclosureMode.PUBLIC, checked(publicOutput).mode)
        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM_TO, checked(publicOutput).policy)
        assertEquals(UserDisclosureMode.NONE, checked(privateOutput).mode)
        assertNull(ScannedPaymentDisclosure.from(output))
        assertNull(ScannedPaymentDisclosure.from(publicOutput.copy(outputIndex = 1)))
        assertNull(ScannedPaymentDisclosure.from(privateOutput.copy(eventType = "deposit")))
        assertNull(ScannedPaymentDisclosure.from(publicOutput.copy(userPrivacyPolicy = 0)))
        assertEquals(checked(publicOutput).policy, checked(publicOutput.copy(eventType = "batch_transfer", outputIndex = 1)).policy)
        assertNull(ScannedPaymentDisclosure.from(publicOutput.copy(eventType = "batch_transfer", outputIndex = 32)))
    }

    @Test fun fieldChoicesAndRecipientTargetMatchTheWirePolicy() {
        for (p in TransferDisclosurePolicy.entries) assertEquals(p, TransferDisclosurePolicy.fromFields(p.disclosesAmount, p.disclosesTo, p.disclosesFrom))
        RootSeed.fromBytes(ByteArray(32) { 9 }).use { seed ->
            ClairveilCore().derivePrivacyMaterial(seed).use { owner ->
                val address = owner.shieldedAddress
                val policy = TransferDisclosurePolicy.AMOUNT
                assertEquals(address.encryptionPublicKey, Bytes32.from(TransferDisclosureOptions.recipientEncrypted(policy, address).targetPubKey))
                val other = requireNotNull(owner.disclosurePublicKey).compressed
                assertEquals(other, Bytes32.from(TransferDisclosureOptions.recipientEncrypted(policy, address, other).targetPubKey))
            }
        }
    }

    @Test fun recipientDisclosureRequiresTheCorrectKeyAndAnAuthenticPayloadForThePayment() {
        fun keyFrom(seed: Byte) = RootSeed.fromBytes(ByteArray(32) { seed }).use { ClairveilCore().derivePrivacyMaterial(it) }
        val commitment = field(11)
        val plain = V2DisclosurePlaintext(V2DisclosurePlane.USER, 0, 1, commitment, Amount128.parse("2"), field(12), null, null, null, null, field(13))
        keyFrom(3).use { recipient ->
            keyFrom(4).use { other ->
                for (target in listOf(recipient.encryptionPublicKey, requireNotNull(recipient.disclosurePublicKey).compressed)) {
                    val prepared = V2DisclosureService.prepareUser(plain, UserDisclosureMode.RECIPIENT_ENCRYPTED, target)
                    val output = PrivacyScanOutputV2(
                        globalSequence = 8,
                        height = 100,
                        outputIndex = 0,
                        eventType = "shielded_transfer",
                        commitment = commitment,
                        userPrivacyPolicy = 1,
                        userDisclosureMode = "USER_DISCLOSURE_MODE_RECIPIENT_ENCRYPTED",
                        userDisclosureDigest = requireNotNull(prepared.digest).toByteArray(),
                        userDisclosureTargetPubKey = prepared.targetPubKey,
                        userDisclosurePayload = prepared.payload
                    )
                    assertTrue(checked(output).opensFor(recipient))
                    assertFalse(checked(output).opensFor(other))
                    assertFalse(checked(output.copy(userPrivacyPolicy = 7)).opensFor(recipient))
                    assertFalse(checked(output.copy(commitment = field(14))).opensFor(recipient))
                    assertFalse(checked(output.copy(userDisclosureDigest = field(15).toByteArray())).opensFor(recipient))
                    assertFalse(checked(output.copy(userDisclosurePayload = ByteArray(32))).opensFor(recipient))
                }
            }
        }
    }

    private fun field(value: Byte) = Bytes32.from(ByteArray(32).also { it[31] = value })
}
