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
import io.clairveil.testing.canonicalDepositProofBytes
import io.clairveil.testing.canonicalNonzeroDepositProofBytes
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProverJsonTest {
    private val core = ClairveilCore()

    @Test
    fun encodeAndDecodeDepositRequestUsesCanonicalV1Contract() {
        val request = DepositProverRequest(
            commitment = Bytes32.fromHex("13e2b840379164d2409f74121551dd22a5952e1a29857898939de91c7997118d"),
            amount = BaseUnits.of(4242),
            assetId = AssetId("uclair"),
            randomness = Bytes32.fromHex("0000000000000000000000000000000000000000000000000000000000000017"),
            receiverSpendPubKey = Hex.decode("3153c1da87e13085b53a042a4255416a3db2355fa64cadc79c757275eb04942a"),
            receiverViewPubKey = Hex.decode("23e3b289fbe895815104c3a97bc2e205da0bdef460f5ad7297444d30a4bc1821")
        )

        val requestJson = JSONObject(ProverJson.encodeDepositRequest(request))
        val payloadJson = requestJson.getJSONObject("payload")

        assertEquals("v1", requestJson.getString("version"))
        assertEquals("v1", payloadJson.getString("version"))
        assertFalse(requestJson.has("assignment"))
        assertFalse(payloadJson.has("asset_denom"))
        assertEquals(request.commitment.toHex(), payloadJson.getString("note_commitment_hex"))
        assertEquals(request.amount.value.toString(), payloadJson.getString("amount"))
        assertEquals(Hex.encode(request.receiverSpendPubKey), payloadJson.getString("receiver_spend_pubkey_hex"))
        assertEquals(Hex.encode(request.receiverViewPubKey), payloadJson.getString("receiver_view_pubkey_hex"))

        val proofBytes = canonicalDepositProofBytes()
        val proof = ProverJson.decodeDepositProof(
            """
            {
              "version": "v1",
              "proof": {
                "version": "v1",
                "note_commitment_hex": "${request.commitment.toHex()}",
                "proof_hex": "${Hex.encode(proofBytes)}"
              }
            }
            """.trimIndent()
        )

        assertEquals("v1", proof.responseVersion)
        assertEquals(request.commitment, proof.noteCommitment)
        assertArrayEquals(proofBytes, proof.proofBytes)
    }

    @Test
    fun depositResponseRejectsNonCanonicalProofAndJsonFraming() {
        val commitment = "13e2b840379164d2409f74121551dd22a5952e1a29857898939de91c7997118d"
        val invalidProof = Hex.encode(ByteArray(DepositProof.DEPOSIT_PROOF_WIRE_SIZE))
        val invalidFrame = """
            {"version":"v1","proof":{"version":"v1","note_commitment_hex":"$commitment","proof_hex":"$invalidProof"}}
        """.trimIndent()
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeDepositProof(invalidFrame)
        }

        val proofHex = Hex.encode(canonicalDepositProofBytes())
        val unknownField = """
            {"version":"v1","proof":{"version":"v1","note_commitment_hex":"$commitment","proof_hex":"$proofHex","extra":true}}
        """.trimIndent()
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeDepositProof(unknownField)
        }
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeDepositProof(
                """{"version":"v1","version":"v1","proof":{"version":"v1","note_commitment_hex":"$commitment","proof_hex":"$proofHex"}}"""
            )
        }
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeDepositProof(
                """{"version":"v1","proof":{"version":"v1","note_commitment_hex":"$commitment","proof_hex":"$proofHex"}} {}"""
            )
        }
    }

    @Test
    fun depositProofAcceptsGoCanonicalNonzeroBn254Frame() {
        DepositProof(
            responseVersion = "v1",
            noteCommitment = Bytes32.fromHex(
                "13e2b840379164d2409f74121551dd22a5952e1a29857898939de91c7997118d"
            ),
            proofBytes = canonicalNonzeroDepositProofBytes()
        )
    }

    @Test
    fun depositRequestRejectsCommitmentMutation() {
        assertThrows(IllegalArgumentException::class.java) {
            DepositProverRequest(
                commitment = Bytes32.fromHex("13e2b840379164d2409f74121551dd22a5952e1a29857898939de91c7997118d"),
                amount = BaseUnits.of(4243),
                assetId = AssetId("uclair"),
                randomness = Bytes32.fromHex("0000000000000000000000000000000000000000000000000000000000000017"),
                receiverSpendPubKey = Hex.decode("3153c1da87e13085b53a042a4255416a3db2355fa64cadc79c757275eb04942a"),
                receiverViewPubKey = Hex.decode("23e3b289fbe895815104c3a97bc2e205da0bdef460f5ad7297444d30a4bc1821")
            )
        }
    }

    @Test
    fun proverErrorResponsePreservesStatusCodeAndRetryPolicy() {
        val busy = ProverJson.decodeHttpError(
            """{"version":"v1","code":"busy","message":"capacity unavailable","retryable":true}""",
            statusCode = 429
        )
        assertEquals(ClairveilProverHttpErrorCode.BUSY, busy.code)
        assertTrue(busy.retryable)

        val proofFailed = ProverJson.decodeHttpError(
            """{"version":"v1","code":"proof_failed","message":"proof generation failed"}""",
            statusCode = 500
        )
        assertEquals(ClairveilProverHttpErrorCode.PROOF_FAILED, proofFailed.code)
        assertFalse(proofFailed.retryable)

        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeHttpError(
                """{"version":"v1","code":"proof_failed","message":"wrong status"}""",
                statusCode = 400
            )
        }
    }

    @Test
    fun runtimeStatusRejectsUnknownFieldsAndInvalidService() {
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeRuntimeStatus(
                """{"version":"v1","status":"ok","service":"clairveil-proverd","extra":true}"""
            )
        }
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeRuntimeStatus(
                """{"version":"v1","status":"ok","service":"other-prover"}"""
            )
        }
    }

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

        val proofBytes = canonicalDepositProofBytes()
        val proof = ProverJson.decodeBatchTransferProof(
            """
            {
              "version": "${ClairveilProtocol.BATCH_TRANSFER_PROVER_RESPONSE_VERSION}",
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

    @Test
    fun proofResponsesRejectLegacyShapesAndNonCanonicalFrames() {
        val payloadHash = "01".repeat(Bytes32.SIZE)
        val proofHex = Hex.encode(canonicalDepositProofBytes())

        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeTransferProof(
                """{"version":"v2","proof":{"response_version":"v2","payload_hash":"$payloadHash","proof_hex":"$proofHex"}}"""
            )
        }
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeWithdrawProof(
                """{"version":"v2","proof":{"version":"v2","payload_hash":"$payloadHash","proof_hex":"01"}}"""
            )
        }
        assertThrows(io.clairveil.core.ClairveilException::class.java) {
            ProverJson.decodeBatchTransferProof(
                """{"proof":{"version":"batch-transfer-proof-v1","request_payload_hash":"$payloadHash","proof_hex":"$proofHex"}}"""
            )
        }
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
