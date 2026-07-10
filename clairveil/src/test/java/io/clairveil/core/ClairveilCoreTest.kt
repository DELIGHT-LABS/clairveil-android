package io.clairveil.core

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class ClairveilCoreTest {
    private val core = ClairveilCore()

    @Test
    fun derivePrivacyMaterialEncodesShieldedAddress() {
        val material = core.derivePrivacyMaterial(seed(), addressPrefix = "clairs", context = "test-chain")

        val decoded = ShieldedAddressCodec.decode(material.shieldedAddress.encoded)

        assertEquals("clairs", decoded.prefix)
        assertEquals(material.encryptionPublicKey, decoded.encryptionPublicKey)
        assertEquals(material.shieldedAddress, decoded)
        assertNotNull(material.disclosurePublicKey)
        assertEquals(Bytes32.SIZE, material.disclosurePublicKey!!.compressed.toByteArray().size)
    }

    @Test
    fun encryptDecryptNoteRoundTripsForOwnerOnly() {
        val owner = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val other = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(32) { (it + 9).toByte() }), context = "test-chain")
        val note = core.createNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(1_000_000),
            recipient = owner.shieldedAddress,
            memo = "deposit"
        )

        val commitment = core.noteCommitment(note)
        val encrypted = core.encryptNote(note)
        val decrypted = core.decryptNote(encrypted, owner)

        assertNotNull(decrypted)
        assertEquals(note, decrypted)
        assertEquals(commitment, core.noteCommitment(decrypted!!))
        assertNull(core.decryptNote(encrypted, other))
    }

    @Test
    fun nullifierIsGoNoteNullifier() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(7), material.shieldedAddress)

        val first = core.nullifier(note, material, scope = "a")
        val second = core.nullifier(note, material, scope = "b")

        assertEquals(first, second)
    }

    @Test
    fun noteEncodingRestoresReferenceAssetId() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(7), material.shieldedAddress)

        val decoded = ClairveilNoteCodec.decode(ClairveilNoteCodec.encode(note))

        assertEquals(AssetId("uclair"), decoded.assetId)
        assertEquals(BaseUnits.of(7), decoded.amount)
    }

    @Test
    fun decodedFieldOnlyNoteCanResolveConfiguredAssetId() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val note = core.createNote(AssetId("atokrw"), BaseUnits.of(7), material.shieldedAddress)

        val decoded = ClairveilNoteCodec.decode(ClairveilNoteCodec.encode(note))
        val resolved = decoded.withResolvedAssetId(AssetId("atokrw"))

        assertEquals(AssetId("atokrw"), resolved.assetId)
        assertEquals(note.assetField, resolved.assetField)
        assertEquals(core.noteCommitment(note), core.noteCommitment(resolved))
    }

    @Test
    fun matchesGoPrivacyWalletGoldenVector() {
        val material = core.derivePrivacyMaterial(
            RootSeed.fromBytes(Hex.decode("0b6c625559e0a67f6b3527c0fe826e29d113c7e20065a5ed8ccf1acf08a5234c")),
            addressPrefix = "clairs"
        )
        assertEquals(
            "clairs19x5u4mf4l4zqcpvr7d809fh4tjy5j50p2mwgky0nj38jpqpj7svndu3hqshu5e3s8w6pea5p30xek5p9flxjf7f44xh7cnfrlsd84pc7upgh3",
            material.shieldedAddress.encoded
        )
        assertEquals("04cd2413b6d4b525ff1c119080ddfbc82e2f91a5d25de20f91f7f4bda103106f", material.spendKey.toHex())
        assertEquals("05471770d1a4159436537c36f7a6755c15a4f1b8ab7f243a2b5f6b5557733fac", material.viewKey.toHex())

        val randomness = BigInteger("1771001")
        val note = ClairveilNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(7),
            recipient = material.shieldedAddress,
            rho = Bytes32.from(GoClairveilCompat.canonicalBytes(randomness)),
            blinding = Bytes32.from(ByteArray(Bytes32.SIZE)),
            memo = "golden-vector",
            receiverSpendPubKeyX = material.spendPublicKey!!.x,
            receiverSpendPubKeyY = material.spendPublicKey.y,
            receiverViewPubKeyX = material.viewPublicKey!!.x,
            receiverViewPubKeyY = material.viewPublicKey.y,
            assetField = GoClairveilCompat.hashString("uclair"),
            randomness = randomness
        )

        assertEquals(
            "7b22727378223a333736383838383135353532333934343632343837313733363434383038393533383137373137383235343737343530353836303130343731343239323935323738303339313336373637372c22727379223a31313733393238303433393938303832393831303232303132343635343137313632343131343233383633383939323739343439313536303837373634303137323735373332343537323936392c22727678223a32313038323032363736303735353236363631353639373435343232313532393834333030363432303636373536393038343736313132393331333730303439343937393532343937303838302c22727679223a333338313933313532353031353339303739343539303335343039313030313936313638333231383337363232353332363534383033383736373037313233303334353231363532303735382c22616d223a372c226173223a373835323537303032343333373139303936323738363138333938303937313737303430343731323932333334313938353739383538383236313236373331343837313634393434343235372c22726e223a313737313030312c226d6d223a22676f6c64656e2d766563746f72227d",
            Hex.encode(ClairveilNoteCodec.encode(note))
        )
        assertEquals("040ca9769b47ec70882162daa846e82dcae14d5d3a5ad2a0ae9e6453c431b204", core.noteCommitment(note).toHex())
        assertEquals("17de68060ab4e6225193aa9f6d7c563f1846518000b3f335a9f77fb658198628", core.nullifier(note, material).toHex())
    }

    @Test
    fun withdrawPlannerRequiresExactMatch() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val spendable = spendableNote(material, amount = 42)

        val selected = ClairveilPlanner.planWithdraw(listOf(spendable), AssetId("uclair"), BaseUnits.of(42))

        assertEquals(spendable.commitment, selected.commitment)
    }

    @Test
    fun transferPlannerSelectsSmallestSufficientFinalPair() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val plan = ClairveilPlanner.planTransferStep(
            spendableNotes = listOf(
                spendableNote(material, amount = 4),
                spendableNote(material, amount = 7),
                spendableNote(material, amount = 20)
            ),
            recipient = TransferRecipient(
                address = material.shieldedAddress,
                assetId = AssetId("uclair"),
                amount = BaseUnits.of(10)
            ),
            changeAddress = material.shieldedAddress
        )

        assertEquals(TransferPlanAction.FINAL_TRANSFER, plan.action)
        assertEquals(BaseUnits.of(11), plan.selectedInputTotal)
        assertEquals(BaseUnits.of(1), plan.change?.amount)
    }

    @Test
    fun transferPlannerRequestsSelfMergeWhenNoPairCanSatisfyTargetYet() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val plan = ClairveilPlanner.planTransferStep(
            spendableNotes = listOf(
                spendableNote(material, amount = 1),
                spendableNote(material, amount = 1),
                spendableNote(material, amount = 8)
            ),
            recipient = TransferRecipient(
                address = material.shieldedAddress,
                assetId = AssetId("uclair"),
                amount = BaseUnits.of(10)
            ),
            changeAddress = material.shieldedAddress
        )

        assertEquals(TransferPlanAction.SELF_MERGE, plan.action)
        assertEquals(BaseUnits.of(9), plan.selectedInputTotal)
        assertEquals(BaseUnits.of(9), plan.recipients.single().amount)
        assertNull(plan.change)
    }

    @Test
    fun transferPlannerReportsZeroDummyNeedForSingleLargeNote() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val selection = ClairveilPlanner.selectTransferInputs(
            spendableNotes = listOf(spendableNote(material, amount = 20)),
            assetId = AssetId("uclair"),
            target = BaseUnits.of(10)
        )

        assertTrue(selection.needsZeroDummy)
        assertEquals(BaseUnits.ZERO, selection.total)
    }

    @Test
    fun transferPayloadBuildsPublicUserDisclosure() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )

        assertEquals(TransferDisclosurePolicy.AMOUNT_TO.wireValue, payload.userPrivacyPolicy)
        assertEquals(UserDisclosureMode.PUBLIC.wireValue, payload.userDisclosureMode)
        assertEquals(ClairveilProtocol.TRANSFER_PAYLOAD_VERSION, payload.version)
        assertEquals(2, payload.viewTags.size)
        assertTrue(payload.viewTags.all { it.size == ClairveilProtocol.VIEW_TAG_LENGTH })
        assertNotNull(payload.preparedUserDisclosure.digest)
        assertTrue(payload.preparedUserDisclosure.targetPubKey.isEmpty())

        val disclosureJson = payload.preparedUserDisclosure.payload.decodeToString()
        assertTrue(disclosureJson.contains(""""plane":"user""""))
        assertTrue(disclosureJson.contains(""""policy":3"""))
        assertTrue(disclosureJson.contains(""""amount":"6""""))
        assertTrue(disclosureJson.contains(""""to_shielded_address":"${material.shieldedAddress.encoded}""""))
        assertTrue(!disclosureJson.contains("from_shielded_address"))
    }

    @Test
    fun decodePublicUserDisclosureDoesNotRequireDisclosureKey() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )

        val decoded = core.decodeUserDisclosure(
            policy = payload.userPrivacyPolicy,
            mode = payload.userDisclosureMode,
            preparedDisclosure = payload.preparedUserDisclosure
        )

        assertEquals(TransferDisclosurePolicy.AMOUNT_TO, decoded.policy)
        assertEquals(UserDisclosureMode.PUBLIC, decoded.mode)
        assertEquals(payload.preparedUserDisclosure.digest, decoded.digest)
        assertTrue(decoded.plaintextText!!.contains(""""amount":"6""""))
        assertTrue(decoded.plaintextText!!.contains(""""to_shielded_address":"${material.shieldedAddress.encoded}""""))
    }

    @Test
    fun transferPayloadBuildsRecipientEncryptedUserDisclosure() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val targetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.recipientEncrypted(
                policy = TransferDisclosurePolicy.AMOUNT_FROM,
                targetPubKey = targetPubKey
            )
        )

        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM.wireValue, payload.userPrivacyPolicy)
        assertEquals(UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue, payload.userDisclosureMode)
        assertArrayEquals(targetPubKey, payload.preparedUserDisclosure.targetPubKey)
        assertTrue(!payload.preparedUserDisclosure.payload.decodeToString().startsWith("{"))

        val decoded = core.decodeUserDisclosure(
            policy = payload.userPrivacyPolicy,
            mode = payload.userDisclosureMode,
            preparedDisclosure = payload.preparedUserDisclosure,
            disclosureKey = material.disclosureKey
        )
        val disclosureJson = decoded.plaintextText!!
        assertTrue(disclosureJson.contains(""""plane":"user""""))
        assertTrue(disclosureJson.contains(""""policy":5"""))
        assertTrue(disclosureJson.contains(""""amount":"6""""))
        assertTrue(disclosureJson.contains(""""from_shielded_address":"${material.shieldedAddress.encoded}""""))
        assertTrue(!disclosureJson.contains("to_shielded_address"))
    }

    @Test(expected = ClairveilException::class)
    fun decodeRecipientEncryptedUserDisclosureRequiresDisclosureKey() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.recipientEncrypted(
                policy = TransferDisclosurePolicy.AMOUNT_FROM,
                targetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
            )
        )

        core.decodeUserDisclosure(
            policy = payload.userPrivacyPolicy,
            mode = payload.userDisclosureMode,
            preparedDisclosure = payload.preparedUserDisclosure
        )
    }

    @Test
    fun transferPayloadBuildsSenderSelfViewDisclosure() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.allPrivate()
        )

        assertNotNull(payload.preparedSelfViewDisclosure.digest)
        assertTrue(payload.preparedSelfViewDisclosure.targetPubKey.isEmpty())
        assertEquals(2, payload.viewTags.size)
        assertArrayEquals(payload.outputs[0].viewTag, payload.viewTags[0])
        assertArrayEquals(payload.outputs[1].viewTag, payload.viewTags[1])

        val plaintext = GoClairveilCompat.asymDecrypt(
            ciphertext = payload.preparedSelfViewDisclosure.payload,
            privateScalar = BigInteger(1, material.disclosureKey.toByteArray())
        )
        val disclosureJson = JSONObject(plaintext.decodeToString())

        assertEquals("v4", disclosureJson.getString("version"))
        assertEquals("self-view", disclosureJson.getString("plane"))
        assertEquals(7, disclosureJson.getInt("policy"))
        assertEquals(0, disclosureJson.getInt("output_index"))
        assertEquals(payload.outputs[0].commitment.toHex(), disclosureJson.getString("commitment_hex"))
        assertEquals(payload.preparedSelfViewDisclosure.digest!!.toHex(), disclosureJson.getString("disclosure_digest_hex"))
        assertEquals("6", disclosureJson.getString("amount"))
        assertEquals(
            GoClairveilCompat.canonicalHex(payload.outputs[0].note.assetField),
            disclosureJson.getString("asset_id_hex")
        )
        assertEquals("uclair", disclosureJson.getString("asset_denom"))
        assertEquals(material.shieldedAddress.encoded, disclosureJson.getString("from_shielded_address"))
        assertEquals(material.shieldedAddress.encoded, disclosureJson.getString("to_shielded_address"))
        assertTrue(payload.preparedSelfViewDisclosure.digest != payload.preparedAuditDisclosure.digest)
    }

    private fun transferPayload(
        material: PrivacyMaterial,
        userDisclosureOptions: TransferDisclosureOptions
    ): TransferPayload {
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
            userDisclosureOptions = userDisclosureOptions
        )
    }

    private fun spendableNote(material: PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        val commitment = core.noteCommitment(note)
        return SpendableNote(
            note = note,
            commitment = commitment,
            merklePath = MerklePath(
                root = Bytes32.from(ByteArray(32) { 1 }),
                siblings = emptyList(),
                leafIndex = 0
            )
        )
    }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(32) { it.toByte() })
}
