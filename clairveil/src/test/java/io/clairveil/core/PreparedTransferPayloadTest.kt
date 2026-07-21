package io.clairveil.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedTransferPayloadTest {
    private val core = ClairveilCore()

    @Test
    fun replaysGoPreparedTransferFixtureHash() {
        val payload = fixturePayload().validate()

        assertEquals(ClairveilProtocol.TRANSFER_PAYLOAD_VERSION, payload.version)
        assertEquals("b92434782255b2976ecc6e36fdc22b76f10462bf1abc2f8a59274718f3903042", payload.payloadHash)
        assertEquals(payload.payloadHash, payload.expectedPayloadHash())
        assertTrue(payload.selfViewDisclosureDigestHex.isNotBlank())
        assertTrue(payload.selfViewDisclosurePayloadHex.isNotBlank())
        assertTrue(payload.viewTagHexes.isNotEmpty())
        assertTrue(payload.ownerSignatureHex.isNotBlank())
        assertTrue(payload.fullDisclosureBlindingHex.isNotBlank())
    }

    @Test(expected = ClairveilException::class)
    fun rejectsSelfViewFieldsForLegacyV1Payloads() {
        fixturePayload().copy(version = PreparedTransferPayload.LEGACY_TRANSFER_PAYLOAD_VERSION_V1)
    }

    @Test(expected = ClairveilException::class)
    fun rejectsViewTagsForLegacyV2Payloads() {
        fixturePayload().copy(
            version = PreparedTransferPayload.LEGACY_TRANSFER_PAYLOAD_VERSION_V2,
            viewTagHexes = listOf("0102", "0304")
        )
    }

    @Test
    fun v3PreparedPayloadMatchesTransferPayloadHashAndViewTags() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(material)

        val prepared = PreparedTransferPayload.fromTransferPayload(payload).validate()
        val decoded = PreparedTransferPayload.fromJson(prepared.toJson(indentSpaces = 2)).validate()

        assertEquals(ClairveilProtocol.TRANSFER_PAYLOAD_VERSION, prepared.version)
        assertEquals(payload.payloadHash().toHex(), prepared.payloadHash)
        assertEquals(payload.preparedSelfViewDisclosure.digest!!.toHex(), prepared.selfViewDisclosureDigestHex)
        assertEquals(Hex.encode(payload.preparedSelfViewDisclosure.payload), prepared.selfViewDisclosurePayloadHex)
        assertEquals(payload.outputs.map { Hex.encode(it.viewTag) }, prepared.viewTagHexes)
        assertEquals(prepared, decoded)
    }

    private fun fixturePayload(): PreparedTransferPayload {
        val bundle = JSONObject(resourceText("conformance/privacy_prover_example_bundle.json"))
        val payloadJson = bundle
            .getJSONObject("transfer")
            .getJSONObject("request")
            .getJSONObject("payload")
        return PreparedTransferPayload.fromJson(payloadJson.toString())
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
            root = Bytes32.from(ByteArray(32) { 1 }),
            creator = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx",
            assetDenom = "uclair",
            auditDisclosureTargetPubKey = material.viewPublicKey!!.compressed.toByteArray(),
            userDisclosureOptions = TransferDisclosureOptions.recipientEncrypted(
                policy = TransferDisclosurePolicy.AMOUNT_FROM_TO,
                targetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
            )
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

    private fun resourceText(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) {
            "Missing test resource: $path"
        }.bufferedReader().use { it.readText() }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() })
}
