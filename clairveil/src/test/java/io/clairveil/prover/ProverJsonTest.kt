package io.clairveil.prover

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosureOptions
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TransferPayload
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProverJsonTest {
    private val core = ClairveilCore()

    @Test
    fun encodeTransferRequestIncludesV3ViewTagsAndSelfViewDisclosure() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(material)

        val requestJson = JSONObject(
            ProverJson.encodeTransferRequest(
                TransferProverRequest(payload = payload)
            )
        )
        val payloadJson = requestJson.getJSONObject("payload")
        val viewTags = payloadJson.getJSONArray("view_tag_hexes")

        assertEquals(ClairveilProtocol.PROVER_REQUEST_VERSION, requestJson.getString("version"))
        assertEquals(ClairveilProtocol.TRANSFER_PAYLOAD_VERSION, payloadJson.getString("version"))
        assertEquals(payload.payloadHash().toHex(), payloadJson.getString("payload_hash"))
        assertEquals(
            payload.preparedSelfViewDisclosure.digest!!.toHex(),
            payloadJson.getString("self_view_disclosure_digest_hex")
        )
        assertEquals(
            Hex.encode(payload.preparedSelfViewDisclosure.payload),
            payloadJson.getString("self_view_disclosure_payload_hex")
        )
        assertEquals(2, viewTags.length())
        assertEquals(Hex.encode(payload.outputs[0].viewTag), viewTags.getString(0))
        assertEquals(Hex.encode(payload.outputs[1].viewTag), viewTags.getString(1))
        assertEquals(ClairveilProtocol.VIEW_TAG_LENGTH * 2, viewTags.getString(0).length)
        assertEquals(ClairveilProtocol.VIEW_TAG_LENGTH * 2, viewTags.getString(1).length)
        assertTrue(payloadJson.has("user_disclosure_digest_hex"))
    }

    private fun transferPayload(material: PrivacyMaterial): TransferPayload {
        return core.buildTransferPayload(
            inputs = listOf(spendableNote(material, amount = 7), spendableNote(material, amount = 3)),
            outputNotes = listOf(
                core.createNote(
                    assetId = AssetId("uclair"),
                    amount = BaseUnits.of(6),
                    recipient = material.shieldedAddress,
                    memo = "recipient"
                )
            ),
            material = material,
            root = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
            creator = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx",
            assetDenom = "uclair",
            auditDisclosureTargetPubKey = material.viewPublicKey!!.compressed.toByteArray(),
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )
    }

    private fun spendableNote(material: PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        val commitment = core.noteCommitment(note)
        return SpendableNote(
            note = note,
            commitment = commitment,
            merklePath = MerklePath(
                root = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
                siblings = listOf(
                    Bytes32.from(ByteArray(Bytes32.SIZE) { 2 }),
                    Bytes32.from(ByteArray(Bytes32.SIZE) { 3 })
                ),
                leafIndex = 2,
                pathHelper = listOf(0, 1)
            )
        )
    }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() })
}
