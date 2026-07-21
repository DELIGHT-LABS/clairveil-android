package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class BatchTransferContractsV1Test {
    private val core = ClairveilCore()

    @Test
    fun batchVectorRootMatchesFixtureGolden() {
        val fixture = fixtureJson("privacy_batch_joinsplit_v1_contract.json")
        val vector = fixture.getJSONObject("vector")
        val values = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_INPUTS) { BigInteger.ZERO }
        vector.getJSONArray("active_values").forEachIndexed { index, value ->
            values[index] = BigInteger(value.toString())
        }

        val root = BatchTransferContractsV1.vectorRoot(
            kind = BatchVectorKindV1.NULLIFIER,
            count = vector.getInt("count"),
            values = values
        )

        assertEquals(vector.getString("root_hex"), GoClairveilCompat.canonicalHex(root))
    }

    @Test
    fun userDisclosureVectorRootMatchesFixtureGolden() {
        val fixture = fixtureJson("privacy_batch_joinsplit_v1_contract.json")
        val disclosure = fixture.getJSONObject("user_disclosure")
        val policies = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { 0 }
        val rawDigests = MutableList(ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS) { BigInteger.ZERO }
        disclosure.getJSONArray("policies").forEachIndexed { index, value ->
            policies[index] = value.toString().toInt()
        }
        disclosure.getJSONArray("raw_digests").forEachIndexed { index, value ->
            rawDigests[index] = BigInteger(value.toString())
        }

        val root = BatchTransferContractsV1.userDisclosureVectorRoot(
            count = disclosure.getInt("count"),
            policies = policies,
            rawDigests = rawDigests
        )

        assertEquals(disclosure.getString("root_hex"), GoClairveilCompat.canonicalHex(root))
    }

    @Test
    fun canonicalBatchPayloadDigestMatchesFixtureGolden() {
        val fixture = fixtureJson("privacy_batch_joinsplit_v1_contract.json")
        val canonical = fixture.getJSONObject("canonical_payload")
        val effect = batchPayloadTestEffect()

        val bytes = BatchTransferContractsV1.canonicalPayloadBytes(effect)
        val digest = BatchTransferContractsV1.payloadDigest(effect)

        assertEquals(canonical.getInt("golden_payload_bytes"), bytes.size)
        assertEquals(canonical.getString("digest_hi"), digest.hi.toString())
        assertEquals(canonical.getString("digest_lo"), digest.lo.toString())
        assertEquals(canonical.getString("digest_hex"), Hex.encode(digest.hi.toFixed16() + digest.lo.toFixed16()))
    }

    @Test
    fun batchEffectIdMatchesFixtureGolden() {
        val fixture = fixtureJson("privacy_batch_joinsplit_v1_contract.json").getJSONObject("effect")

        val effectId = BatchTransferContractsV1.batchEffectId(
            chainDomainHi = BigInteger(fixture.getString("chain_domain_hi")),
            chainDomainLo = BigInteger(fixture.getString("chain_domain_lo")),
            merkleRoot = BigInteger(fixture.getString("merkle_root")),
            inputCount = fixture.getInt("input_count"),
            outputCount = fixture.getInt("output_count"),
            nullifierRoot = BigInteger(fixture.getString("nullifier_root")),
            commitmentRoot = BigInteger(fixture.getString("commitment_root")),
            userDisclosureRoot = BigInteger(fixture.getString("user_disclosure_root")),
            fullDisclosureRoot = BigInteger(fixture.getString("full_disclosure_root")),
            payloadDigestHi = BigInteger(fixture.getString("payload_digest_hi")),
            payloadDigestLo = BigInteger(fixture.getString("payload_digest_lo")),
            expiresAtUnix = fixture.getLong("expires_at_unix")
        )

        assertEquals(fixture.getString("id_hex"), effectId.toHex())
    }

    @Test
    fun coreBuildsPreparedBatchTransferPayloadWithCanonicalEffectFields() {
        val material = core.derivePrivacyMaterial(seed())
        val plan = core.planBatchTransfer(
            spendableNotes = listOf(spendableNote(material, 7)),
            payments = listOf(
                BatchTransferPayment(
                    recipient = material.shieldedAddress,
                    assetId = AssetId("uclair"),
                    amount = BaseUnits.of(7),
                    disclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT)
                )
            ),
            material = material
        )

        val payload = core.buildBatchTransferPayload(
            plan = plan,
            material = material,
            creator = "clair1relayer",
            chainId = "clairveil-local-1",
            expiresAtUnix = 2_000_000_000L,
            auditKeyId = "audit-key.production-1",
            auditKeyEpoch = 9,
            auditDisclosureTargetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
        )

        assertEquals(ClairveilProtocol.BATCH_TRANSFER_PAYLOAD_VERSION, payload.version)
        assertEquals(1, payload.inputs.size)
        assertEquals(1, payload.outputs.size)
        assertEquals(BatchTransferOutputKind.PAYMENT, payload.outputs.single().kind)
        assertEquals("payment", payload.outputs.single().note.memo)
        assertEquals(payload.payloadDigest().hi, payload.payloadDigestHi)
        assertEquals(payload.payloadDigest().lo, payload.payloadDigestLo)
        assertEquals(64, payload.payloadHash.length)
        assertEquals(64, payload.ownerSignature.size)
        assertTrue(payload.messageOutputs.single().userDisclosurePayload.isNotEmpty())
        assertTrue(payload.messageOutputs.single().selfViewDisclosurePayload.isNotEmpty())
        assertFalse(payload.goPayloadHashJsonSource().contains(""""creator""""))
        assertTrue(payload.goPayloadHashJsonSource().contains(""""payload_hash":"""""))

        val userDisclosure = core.decodeBatchUserDisclosure(
            outputIndex = 0,
            output = payload.messageOutputs.single()
        )
        val auditDisclosure = core.decodeBatchAuditDisclosure(
            outputIndex = 0,
            output = payload.messageOutputs.single(),
            disclosureKey = material.disclosureKey
        )

        assertEquals(DisclosurePlane.USER, userDisclosure.payload.plane)
        assertEquals(DisclosurePlane.AUDIT, auditDisclosure.payload.plane)
        assertTrue(userDisclosure.verification.verified)
        assertTrue(auditDisclosure.verification.verified)
    }

    private fun batchPayloadTestEffect(): BatchTransferEffectV1 =
        BatchTransferEffectV1(
            root = field(31),
            nullifiers = listOf(field(5), field(7)),
            outputs = listOf(
                BatchTransferMessageOutput(
                    commitment = field(11),
                    cipherText = envelope(EncryptedEnvelopeKindV1.TRANSFER_NOTE),
                    viewTag = byteArrayOf(1, 2),
                    userPrivacyPolicy = 0,
                    userDisclosureMode = 0,
                    fullDisclosureDigest = field(13).toByteArray(),
                    auditDisclosurePayload = envelope(EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE),
                    selfViewDisclosurePayload = envelope(EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE)
                ),
                BatchTransferMessageOutput(
                    commitment = field(17),
                    cipherText = envelope(EncryptedEnvelopeKindV1.TRANSFER_NOTE),
                    viewTag = byteArrayOf(3, 4),
                    userPrivacyPolicy = TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue,
                    userDisclosureMode = UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue,
                    userDisclosureDigest = field(19).toByteArray(),
                    userDisclosureTargetPubKey = point(23),
                    userDisclosurePayload = envelope(EncryptedEnvelopeKindV1.USER_DISCLOSURE),
                    fullDisclosureDigest = field(29).toByteArray(),
                    auditDisclosurePayload = envelope(EncryptedEnvelopeKindV1.AUDIT_DISCLOSURE),
                    selfViewDisclosurePayload = envelope(EncryptedEnvelopeKindV1.SELF_VIEW_DISCLOSURE)
                )
            ),
            auditKeyId = "audit-key.production-1",
            auditKeyEpoch = 9,
            auditDisclosureTargetPubKey = point(37),
            expiresAtUnix = 2_000_000_000L
        )

    private fun spendableNote(material: PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        return SpendableNote(
            note = note,
            commitment = core.noteCommitment(note),
            nullifier = core.nullifier(note, material),
            merklePath = MerklePath(
                root = field(31),
                siblings = List(32) { field(100 + it) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            )
        )
    }

    private fun field(value: Int): Bytes32 =
        Bytes32.from(GoClairveilCompat.canonicalBytes(BigInteger.valueOf(value.toLong())))

    private fun point(scalar: Int): ByteArray =
        GoClairveilCompat.encodePoint(GoClairveilCompat.derivePublicKey(BigInteger.valueOf(scalar.toLong())))

    private fun envelope(kind: EncryptedEnvelopeKindV1): ByteArray =
        FixedPayloadV1.wrapEncryptedEnvelope(kind, ByteArray(kind.ciphertextSize))

    private fun fixtureJson(name: String): org.json.JSONObject =
        org.json.JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream("conformance/$name")) {
                "Missing test resource: $name"
            }.bufferedReader().use { it.readText() }
        )

    private fun org.json.JSONArray.forEachIndexed(block: (Int, Any) -> Unit) {
        for (index in 0 until length()) {
            block(index, get(index))
        }
    }

    private fun BigInteger.toFixed16(): ByteArray {
        val raw = toByteArray().dropWhile { it.toInt() == 0 }.toByteArray()
        return ByteArray(16 - raw.size) + raw
    }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() })
}
