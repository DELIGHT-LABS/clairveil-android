package io.clairveil.prover

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferPayment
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
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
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

    @Test
    fun encodeAndDecodeBatchTransferRequestUsesLatestContract() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = batchTransferPayload(material)

        val requestJson = JSONObject(
            ProverJson.encodeBatchTransferRequest(
                BatchTransferProverRequest(payload = payload)
            )
        )
        val payloadJson = requestJson.getJSONObject("payload")

        assertEquals(ClairveilProtocol.BATCH_TRANSFER_PROVER_REQUEST_VERSION, requestJson.getString("version"))
        assertEquals(ClairveilProtocol.BATCH_TRANSFER_PAYLOAD_VERSION, payloadJson.getString("version"))
        assertEquals(payload.payloadHash, payloadJson.getString("payload_hash"))
        assertEquals(payload.auditKeyId, payloadJson.getString("audit_key_id"))
        assertEquals(payload.auditKeyEpoch, payloadJson.getLong("audit_key_epoch"))

        val proofBytes = byteArrayOf(1, 2, 3)
        val proof = ProverJson.decodeBatchTransferProof(
            """
            {
              "proof": {
                "version": "${ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION}",
                "request_payload_hash": "${payload.payloadHash}",
                "proof": "${String(Base64.encode(proofBytes), Charsets.US_ASCII)}",
                "circuit_set_id": "${ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID}",
                "artifact_checksum": "sha256:abc"
              }
            }
            """.trimIndent()
        )

        assertEquals(payload.payloadHash, proof.requestPayloadHash)
        assertArrayEquals(proofBytes, proof.proofBytes)
        assertEquals(ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID, proof.circuitSetId)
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

    private fun batchTransferPayload(material: PrivacyMaterial) =
        core.buildBatchTransferPayload(
            plan = core.planBatchTransfer(
                spendableNotes = listOf(batchSpendableNote(material, 7)),
                payments = listOf(
                    BatchTransferPayment(
                        recipient = material.shieldedAddress,
                        assetId = AssetId("uclair"),
                        amount = BaseUnits.of(7)
                    )
                ),
                material = material
            ),
            material = material,
            creator = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L,
            auditKeyId = "audit-key.production-1",
            auditKeyEpoch = 9,
            auditDisclosureTargetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
        )

    private fun batchSpendableNote(material: PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        val commitment = core.noteCommitment(note)
        return SpendableNote(
            note = note,
            commitment = commitment,
            merklePath = MerklePath(
                root = Bytes32.from(ByteArray(Bytes32.SIZE) { 9 }),
                siblings = List(32) { Bytes32.from(ByteArray(Bytes32.SIZE) { (10 + it).toByte() }) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            ),
            nullifier = core.nullifier(note, material)
        )
    }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() })
}
