package io.clairveil.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisclosureV4Test {
    private val core = ClairveilCore()

    @Test
    fun decodesPublicUserDisclosureAndVerifiesDigest() {
        val transfer = buildTransfer(userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO))

        val decoded = core.decodePublicUserDisclosure(transfer.payload.preparedUserDisclosure)

        assertEquals(DisclosurePlane.USER, decoded.payload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_TO.wireValue, decoded.payload.policy)
        assertEquals("7", decoded.payload.amount!!.value.toString())
        assertEquals(transfer.recipient.shieldedAddress.encoded, decoded.payload.toShieldedAddress)
        assertTrue(decoded.verification.verified)
        assertTrue(decoded.verification.localDisclosureDigestMatch)
    }

    @Test
    fun decryptsRecipientEncryptedUserDisclosureAndVerifiesDigest() {
        val transfer = buildTransfer(
            userDisclosureOptions = TransferDisclosureOptions.recipientEncrypted(
                policy = TransferDisclosurePolicy.AMOUNT_FROM_TO,
                targetPubKey = buildTransferRecipient().disclosurePublicKey!!.compressed.toByteArray()
            )
        )

        val decoded = core.decodeRecipientEncryptedUserDisclosure(
            preparedDisclosure = transfer.payload.preparedUserDisclosure,
            disclosureKey = transfer.recipient.disclosureKey
        )

        assertEquals(DisclosurePlane.USER, decoded.payload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, decoded.payload.policy)
        assertEquals(transfer.sender.shieldedAddress.encoded, decoded.payload.fromShieldedAddress)
        assertEquals(transfer.recipient.shieldedAddress.encoded, decoded.payload.toShieldedAddress)
        assertTrue(decoded.verification.verified)
    }

    @Test
    fun decryptsAuditDisclosureAndVerifiesDigest() {
        val transfer = buildTransfer(
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )

        val decoded = core.decodeAuditDisclosure(
            preparedDisclosure = transfer.payload.preparedAuditDisclosure,
            disclosureKey = transfer.auditor.disclosureKey
        )

        assertEquals(DisclosurePlane.AUDIT, decoded.payload.plane)
        assertEquals("uclair", decoded.payload.assetDenom)
        assertEquals(transfer.sender.shieldedAddress.encoded, decoded.payload.fromShieldedAddress)
        assertEquals(transfer.recipient.shieldedAddress.encoded, decoded.payload.toShieldedAddress)
        assertTrue(decoded.verification.verified)
        assertTrue(decoded.verification.assetDenomVerified)
    }

    @Test
    fun decryptsSelfViewDisclosureAndVerifiesDigest() {
        val transfer = buildTransfer(
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )

        val decoded = core.decodeSelfViewDisclosure(
            preparedDisclosure = transfer.payload.preparedSelfViewDisclosure,
            disclosureKey = transfer.sender.disclosureKey
        )

        assertEquals(DisclosurePlane.SELF_VIEW, decoded.payload.plane)
        assertEquals("uclair", decoded.payload.assetDenom)
        assertEquals(transfer.sender.shieldedAddress.encoded, decoded.payload.fromShieldedAddress)
        assertEquals(transfer.recipient.shieldedAddress.encoded, decoded.payload.toShieldedAddress)
        assertTrue(decoded.verification.verified)
    }

    @Test
    fun rejectsTamperedDisclosureDigestWithSdkError() {
        val transfer = buildTransfer(userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO))
        val digest = transfer.payload.preparedUserDisclosure.digest!!.toHex()
        val tamperedPayload = transfer.payload.preparedUserDisclosure.payload
            .decodeToString()
            .replace(digest, "0".repeat(digest.length))
            .encodeToByteArray()

        try {
            core.decodePublicUserDisclosure(
                preparedDisclosure = transfer.payload.preparedUserDisclosure.copy(payload = tamperedPayload)
            )
        } catch (error: ClairveilException) {
            assertEquals(ClairveilErrorCode.DISCLOSURE_DIGEST_MISMATCH, error.code)
            assertTrue(error.message!!.contains("Disclosure digest mismatch"))
            return
        }
        throw AssertionError("Expected disclosure digest mismatch")
    }

    @Test
    fun verifiesGoDisclosureFixtureSummaries() {
        val fixture = JSONObject(resourceText("conformance/privacy_send_capable_reference_flow.json"))
            .getJSONObject("transfer")

        val user = disclosureFromSummary(fixture.getJSONObject("user_disclosure"))
        val audit = disclosureFromSummary(fixture.getJSONObject("audit_disclosure"))
        val selfView = disclosureFromSummary(fixture.getJSONObject("self_view_disclosure"))

        assertTrue(core.verifyDisclosurePayload(user, user.disclosureDigest).verified)
        assertTrue(core.verifyDisclosurePayload(audit, audit.disclosureDigest).verified)
        assertTrue(core.verifyDisclosurePayload(selfView, selfView.disclosureDigest).verified)
    }

    private fun buildTransfer(userDisclosureOptions: TransferDisclosureOptions): DisclosureFixtureTransfer {
        val sender = buildTransferSender()
        val recipient = buildTransferRecipient()
        val auditor = buildTransferAuditor()
        val payload = core.buildTransferPayload(
            inputs = listOf(spendableNote(sender, amount = 9), spendableNote(sender, amount = 5)),
            outputNotes = listOf(
                core.createNote(
                    assetId = AssetId("uclair"),
                    amount = BaseUnits.of(7),
                    recipient = recipient.shieldedAddress,
                    memo = "recipient"
                )
            ),
            material = sender,
            root = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
            creator = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx",
            assetDenom = "uclair",
            auditDisclosureTargetPubKey = auditor.disclosurePublicKey!!.compressed.toByteArray(),
            userDisclosureOptions = userDisclosureOptions
        )
        return DisclosureFixtureTransfer(
            payload = payload,
            sender = sender,
            recipient = recipient,
            auditor = auditor
        )
    }

    private fun disclosureFromSummary(summary: JSONObject): DisclosureV4Payload {
        val assetDenom = summary.optString("asset_denom").takeIf { it.isNotBlank() }
        return DisclosureV4Payload(
            plane = DisclosurePlane.fromWireValue(summary.getString("plane")),
            policy = policyFromLabel(summary.getString("policy")).wireValue,
            outputIndex = summary.getInt("output_index"),
            commitment = Bytes32.fromHex(summary.getString("commitment_hex")),
            disclosureDigest = Bytes32.fromHex(summary.getString("digest_hex")),
            amount = summary.optString("amount").takeIf { it.isNotBlank() }?.let(BaseUnits::parse),
            assetId = assetDenom?.let { Bytes32.from(GoClairveilCompat.canonicalBytes(GoClairveilCompat.hashString(it))) },
            assetDenom = assetDenom,
            fromShieldedAddress = summary.optString("from_shielded_address").takeIf { it.isNotBlank() },
            toShieldedAddress = summary.optString("to_shielded_address").takeIf { it.isNotBlank() }
        )
    }

    private fun policyFromLabel(label: String): TransferDisclosurePolicy = when (label) {
        "all-private" -> TransferDisclosurePolicy.ALL_PRIVATE
        "amount" -> TransferDisclosurePolicy.AMOUNT
        "to" -> TransferDisclosurePolicy.TO
        "amount-to" -> TransferDisclosurePolicy.AMOUNT_TO
        "from" -> TransferDisclosurePolicy.FROM
        "amount-from" -> TransferDisclosurePolicy.AMOUNT_FROM
        "from-to" -> TransferDisclosurePolicy.FROM_TO
        "amount-from-to" -> TransferDisclosurePolicy.AMOUNT_FROM_TO
        "audit-full", "self-view-full" -> TransferDisclosurePolicy.AMOUNT_FROM_TO
        else -> error("Unsupported fixture policy label $label")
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

    private fun buildTransferSender(): PrivacyMaterial = material(offset = 0)

    private fun buildTransferRecipient(): PrivacyMaterial = material(offset = 9)

    private fun buildTransferAuditor(): PrivacyMaterial = material(offset = 17)

    private fun material(offset: Int): PrivacyMaterial =
        core.derivePrivacyMaterial(
            RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { index -> (index + offset).toByte() }),
            context = "test-chain"
        )

    private data class DisclosureFixtureTransfer(
        val payload: TransferPayload,
        val sender: PrivacyMaterial,
        val recipient: PrivacyMaterial,
        val auditor: PrivacyMaterial
    )
}
