package io.clairveil.core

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
            assetField = GoClairveilCompat.assetIdField("uclair"),
            randomness = randomness
        )

        assertEquals(
            "8f38f7a201fa5952e2cc1a79430a4d090001000008551d7746f8249cad179e3978c6989c2b938a1e62dc62de903a2cabbd18c3fd19f43280204f94f3118bdc56e15149895cf5a6f24ef383050c44fd35edcaa9292e9c01194cac32127f05907eba6242cfda07838e01ccdd59703b472bc66bc980077a1afc234decafa935f924cd4f25509bcd8b81f61cb43b3066ca2f0437f2360000000000000007238d5f23e4d918d40b0982ce3aef16a75c4d1760193d1c3b30b9f5df681903ca00000000000000000000000000000000000000000000000000000000001b05f9000d676f6c64656e2d766563746f7200000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000",
            Hex.encode(ClairveilNoteCodec.encode(note))
        )
        assertEquals("2a1e6d82d85daa4492b715757f758a1902fe07cddfcf52ac47aee47b489a58b4", core.noteCommitment(note).toHex())
        assertEquals("10c686f41406a64f3132cbb11c2ce925443e220e0c48766538988500da1312eb", core.nullifier(note, material).toHex())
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

        val disclosure = core.decodePublicUserDisclosure(payload.preparedUserDisclosure)
        assertEquals(DisclosurePlane.USER, disclosure.payload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_TO.wireValue, disclosure.payload.policy)
        assertEquals("6", disclosure.payload.amount!!.value.toString())
        assertEquals(material.shieldedAddress.encoded, disclosure.payload.toShieldedAddress)
        assertNull(disclosure.payload.fromShieldedAddress)
    }

    @Test
    fun decodePublicUserDisclosureDoesNotRequireDisclosureKey() {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val payload = transferPayload(
            material = material,
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )

        val decoded = core.decodePublicUserDisclosure(payload.preparedUserDisclosure)

        assertEquals(TransferDisclosurePolicy.AMOUNT_TO.wireValue, decoded.payload.policy)
        assertEquals(payload.preparedUserDisclosure.digest, decoded.payload.disclosureDigest)
        assertEquals("6", decoded.payload.amount!!.value.toString())
        assertEquals(material.shieldedAddress.encoded, decoded.payload.toShieldedAddress)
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

        val decoded = core.decodeRecipientEncryptedUserDisclosure(
            preparedDisclosure = payload.preparedUserDisclosure,
            disclosureKey = material.disclosureKey
        )
        assertEquals(DisclosurePlane.USER, decoded.payload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM.wireValue, decoded.payload.policy)
        assertEquals("6", decoded.payload.amount!!.value.toString())
        assertEquals(material.shieldedAddress.encoded, decoded.payload.fromShieldedAddress)
        assertNull(decoded.payload.toShieldedAddress)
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

        val disclosure = core.decodeSelfViewDisclosure(
            preparedDisclosure = payload.preparedSelfViewDisclosure,
            disclosureKey = material.disclosureKey
        )

        assertEquals(DisclosurePlane.SELF_VIEW, disclosure.payload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, disclosure.payload.policy)
        assertEquals(0, disclosure.payload.outputIndex)
        assertEquals(payload.outputs[0].commitment, disclosure.payload.commitment)
        assertEquals(payload.preparedSelfViewDisclosure.digest, disclosure.payload.disclosureDigest)
        assertEquals("6", disclosure.payload.amount!!.value.toString())
        assertEquals(Bytes32.from(GoClairveilCompat.canonicalBytes(payload.outputs[0].note.assetField)), disclosure.payload.assetId)
        assertEquals("uclair", disclosure.payload.assetDenom)
        assertEquals(material.shieldedAddress.encoded, disclosure.payload.fromShieldedAddress)
        assertEquals(material.shieldedAddress.encoded, disclosure.payload.toShieldedAddress)
        assertEquals(payload.preparedAuditDisclosure.digest, payload.preparedSelfViewDisclosure.digest)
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
