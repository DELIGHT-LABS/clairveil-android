package io.clairveil.conformance
import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.BatchTransferPayment
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilEventDecryptor
import io.clairveil.core.ClairveilNoteCodec
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.DisclosurePlane
import io.clairveil.core.EncryptedNote
import io.clairveil.core.GoClairveilCompat
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.PreparedWithdrawPayload
import io.clairveil.core.PrivacyMaterial
import io.clairveil.core.RootSeed
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosureOptions
import io.clairveil.core.TransferDisclosurePolicy
import io.clairveil.core.TransferPayload
import io.clairveil.core.WithdrawPayload
import io.clairveil.cosmos.ClairveilCosmosConfig
import io.clairveil.cosmos.CosmosClairveilTxBuilder
import io.clairveil.prover.BatchTransferProverRequest
import io.clairveil.prover.DepositProverRequest
import io.clairveil.prover.HttpClairveilProverClient
import io.clairveil.prover.ProverHttpTransport
import io.clairveil.prover.TransferProverRequest
import io.clairveil.prover.WithdrawProverRequest
import io.clairveil.testing.canonicalDepositProofBytes
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class ClairveilConformanceTest {
    private val core = ClairveilCore()

    @Test
    fun bundledConformanceDirectoryLoadsAllFixtures() {
        val directory = File(
            checkNotNull(javaClass.classLoader?.getResource("conformance")) {
                "Missing conformance resource directory"
            }.toURI()
        )

        val loaded = ClairveilConformanceLoader.loadDirectory(directory)

        assertEquals(ClairveilConformanceFixture.entries.size, loaded.fixtures.size)
        assertTrue(
            loaded[ClairveilConformanceFixture.PRIVACY_RELAY_WITHDRAW_CONTRACT]
                .rawJson.contains(""""type_url": "/clairveil.privacy.v1.MsgWithdraw"""")
        )
    }

    @Test
    fun walletGoldenVectorsMatchAndroidCore() {
        val vectors = fixtureJson("conformance/privacy_wallet_golden_vectors.json")
        val senderRoot = vectors.getJSONObject("sender_root_seed")
        val recipientRoot = vectors.getJSONObject("recipient_root_seed")
        val senderFixture = vectors.getJSONObject("sender")
        val recipientFixture = vectors.getJSONObject("recipient")

        val senderMaterial = assertRootSeedAndIdentity(senderRoot, senderFixture)
        val recipientMaterial = assertRootSeedAndIdentity(recipientRoot, recipientFixture)

        val encryptedNoteHex = vectors.getJSONObject("note").getString("encrypted_note_hex")
        val encryptedNote = EncryptedNote.fromBytes(Hex.decode(encryptedNoteHex))
        val note = requireNotNull(core.decryptNote(encryptedNote, senderMaterial))

        assertEquals(vectors.getJSONObject("note").getString("note_plaintext_hex"), Hex.encode(ClairveilNoteCodec.encode(note)))
        assertEquals(vectors.getJSONObject("note").getString("amount"), note.amount.value.toString())
        assertEquals(vectors.getJSONObject("note").getString("denom"), note.assetId.value)
        assertEquals(vectors.getJSONObject("note").getString("memo"), note.memo)
        assertEquals(vectors.getJSONObject("note").getString("commitment_hex"), core.noteCommitment(note).toHex())
        assertEquals(vectors.getJSONObject("note").getString("nullifier_hex"), core.nullifier(note, senderMaterial).toHex())

        val disclosure = vectors.getJSONObject("disclosure")
        val publicPayload = core.decodeDisclosurePayloadHex(disclosure.getString("payload_plaintext_hex"))
        val verification = core.verifyDisclosurePayload(
            payload = publicPayload,
            onChainDisclosureDigest = Bytes32.fromHex(disclosure.getString("digest_hex"))
        )
        val decryptedDisclosure = core.decryptDisclosurePayloadHex(
            disclosure.getString("ciphertext_hex"),
            recipientMaterial.disclosureKey
        )

        assertEquals(DisclosurePlane.USER, publicPayload.plane)
        assertEquals(TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, publicPayload.policy)
        assertEquals(listOf("amount", "from_shielded_address", "to_shielded_address"), publicPayload.disclosedFields)
        assertEquals(vectors.getJSONObject("note").getString("amount"), publicPayload.amount!!.value.toString())
        assertEquals(vectors.getJSONObject("note").getString("denom"), publicPayload.assetDenom)
        assertEquals(senderFixture.getString("shielded_address"), publicPayload.fromShieldedAddress)
        assertEquals(recipientFixture.getString("shielded_address"), publicPayload.toShieldedAddress)
        assertTrue(verification.verified)
        assertTrue(verification.localDisclosureDigestMatch)
        assertTrue(verification.onChainDisclosureDigestUsed)
        assertTrue(verification.onChainDisclosureDigestMatch == true)
        assertEquals(publicPayload, decryptedDisclosure)
    }

    @Test
    fun readonlyReferenceBundleMatchesRecoveredWalletState() {
        val vectors = fixtureJson("conformance/privacy_wallet_golden_vectors.json")
        val bundle = fixtureJson("conformance/privacy_wallet_readonly_reference_bundle.json")
        val senderMaterial = materialFromRootFixture(vectors.getJSONObject("sender_root_seed"))
        val senderFixture = vectors.getJSONObject("sender")
        val recipientFixture = vectors.getJSONObject("recipient")
        val note = requireNotNull(
            core.decryptNote(
                EncryptedNote.fromBytes(Hex.decode(vectors.getJSONObject("note").getString("encrypted_note_hex"))),
                senderMaterial
            )
        )
        val noteBytes = ClairveilNoteCodec.encode(note)
        val commitment = core.noteCommitment(note)
        val depositScan = ClairveilEventDecryptor(core).decrypt(
            events = listOf(
                NormalizedPrivacyEvent.Deposit(
                    heightOrBlock = vectors.getJSONObject("scan").getLong("height"),
                    txHash = vectors.getJSONObject("scan").getString("tx_hash_hex"),
                    commitment = commitment,
                    encryptedNote = EncryptedNote.fromBytes(Hex.decode(vectors.getJSONObject("note").getString("encrypted_note_hex")))
                )
            ),
            material = senderMaterial
        )
        val transferCiphertext = GoClairveilCompat.asymEncrypt(
            noteBytes,
            GoClairveilCompat.decodePoint(senderMaterial.viewPublicKey!!.compressed.toByteArray())
        )
        val transferScan = ClairveilEventDecryptor(core).decrypt(
            events = listOf(
                NormalizedPrivacyEvent.ShieldedTransfer(
                    heightOrBlock = vectors.getJSONObject("scan").getLong("height"),
                    txHash = vectors.getJSONObject("scan").getString("tx_hash_hex"),
                    commitments = listOf(commitment),
                    encryptedNotes = listOf(EncryptedNote.fromEciesBytes(transferCiphertext)),
                    nullifiers = emptyList()
                )
            ),
            material = senderMaterial
        )

        assertEquals("v1", bundle.getString("schema_version"))
        assertEquals(senderFixture.getString("shielded_address"), bundle.getJSONObject("sender").getJSONObject("show_address").getString("address"))
        assertEquals(senderMaterial.viewKey.toHex(), bundle.getJSONObject("sender").getJSONObject("show_view_key").getString("incoming_viewing_key_hex"))
        assertEquals(senderFixture.getString("view_pubkey_hex"), bundle.getJSONObject("sender").getJSONObject("show_view_key").getString("view_public_key_hex"))
        assertEquals(senderFixture.getString("disclosure_pubkey_hex"), bundle.getJSONObject("sender").getJSONObject("show_disclosure_pubkey").getString("public_key_hex"))
        assertEquals(recipientFixture.getString("shielded_address"), bundle.getJSONObject("recipient").getJSONObject("show_address").getString("address"))

        val disclosure = bundle.getJSONObject("disclosure")
        assertEquals("user", disclosure.getString("plane"))
        assertEquals("recipient-encrypted", disclosure.getString("delivery"))
        assertEquals("amount-from-to", disclosure.getString("policy"))
        assertEquals(vectors.getJSONObject("note").getString("amount"), disclosure.getString("amount"))
        assertEquals(vectors.getJSONObject("note").getString("denom"), disclosure.getString("asset_denom"))
        assertTrue(disclosure.getBoolean("verified"))

        assertRecoveredNote(bundle.getJSONObject("scan").getJSONArray("deposit_found").getJSONObject(0), depositScan, senderMaterial)
        assertRecoveredNote(bundle.getJSONObject("scan").getJSONArray("transfer_found").getJSONObject(0), transferScan, senderMaterial)
    }

    @Test
    fun browserSignerProviderContractMatchesAndroidContracts() {
        val vectors = fixtureJson("conformance/privacy_wallet_golden_vectors.json")
        val contract = fixtureJson("conformance/privacy_browser_signer_provider_contract.json")
        val senderMaterial = materialFromRootFixture(vectors.getJSONObject("sender_root_seed"))

        assertEquals("v2", contract.getString("schema_version"))
        assertEquals(
            vectors.getJSONObject("sender_root_seed").getString("address"),
            contract.getJSONObject("root_signer").getJSONObject("get_account_response").getString("transparent_address")
        )
        assertEquals(
            vectors.getJSONObject("sender_root_seed").getString("signing_message_hex"),
            contract.getJSONObject("root_signer").getJSONObject("sign_request").getString("message_hex")
        )
        assertEquals(
            senderMaterial.shieldedAddress.encoded,
            contract.getJSONObject("root_signer").getJSONObject("expected_derived").getString("shielded_address")
        )
        assertEquals(
            senderMaterial.disclosurePublicKey!!.compressed.toHex(),
            contract.getJSONObject("root_signer").getJSONObject("expected_derived").getString("disclosure_pubkey_hex")
        )

        val disclosureConfig = contract.getJSONObject("wallet_info_provider").getJSONObject("disclosure_config_response")
        assertEquals(ClairveilProtocol.FIXED_PAYLOAD_VERSION, disclosureConfig.getString("payload_version"))
        assertTrue(disclosureConfig.getBoolean("audit_disclosure_required"))
        assertEquals(expectedPolicyLabels(), jsonStringList(disclosureConfig.getJSONArray("supported_user_policies")))
        assertEquals(expectedModeLabels(), jsonStringList(disclosureConfig.getJSONArray("supported_user_modes")))

        val treeState = contract.getJSONObject("wallet_info_provider").getJSONObject("tree_state_response")
        assertEquals(32, treeState.getInt("depth"))
        assertTrue(treeState.getBoolean("initialized"))
        assertEquals(4_294_967_296L, treeState.getLong("max_leaves"))
        assertEquals(4_294_967_289L, treeState.getLong("remaining_leaves"))

        val scanProvider = contract.getJSONObject("scan_provider")
        assertEquals(
            listOf("deposit", "shielded_transfer"),
            jsonStringList(scanProvider.getJSONObject("scan_events_request").getJSONArray("event_types"))
        )
        assertEquals(
            vectors.getJSONObject("note").getString("encrypted_note_hex"),
            scanProvider
                .getJSONObject("scan_events_response")
                .getJSONArray("events")
                .getJSONObject(0)
                .getJSONArray("outputs")
                .getJSONObject(0)
                .getString("encrypted_note_hex")
        )
        assertEquals(
            vectors.getJSONObject("note").getString("encrypted_note_hex"),
            scanProvider
                .getJSONObject("search_privacy_events_response")
                .getJSONArray("events")
                .getJSONObject(0)
                .getJSONArray("attributes")
                .getJSONObject(1)
                .getString("value")
        )
        assertEquals(
            vectors.getJSONObject("note").getString("nullifier_hex"),
            scanProvider.getJSONObject("check_nullifier_request").getString("nullifier_hex")
        )
        assertFalse(scanProvider.getJSONObject("check_nullifier_response").getBoolean("used"))

        val sendProvider = contract.getJSONObject("send_provider")
        assertEquals(
            vectors.getJSONObject("recipient").getString("disclosure_pubkey_hex"),
            sendProvider.getJSONObject("audit_config_response").getString("audit_master_pubkey_hex")
        )
        assertEquals(
            vectors.getJSONObject("note").getString("commitment_hex"),
            sendProvider.getJSONObject("merkle_path_request").getString("commitment_hex")
        )
    }

    @Test
    fun relayWithdrawContractMatchesAndroidPreparedWithdrawMessage() {
        val fixture = fixtureJson("conformance/privacy_relay_withdraw_contract.json")
        val payload = PreparedWithdrawPayload.fromJson(
            fixture.getJSONObject("request").getJSONObject("payload").toString()
        ).validate(
            nowUnix = 1_000L,
            expectedChainId = "clairveil-local-1",
            expectedDenom = "uclair",
            expectedRecipientPrefix = "clair"
        )
        val relayerAddress = fixture.getJSONObject("relayer").getString("address")
        val msg = CosmosClairveilTxBuilder(
            ClairveilCosmosConfig(restEndpoint = "http://127.0.0.1")
        ).buildPreparedWithdrawMsg(relayerAddress, payload)
        val expected = fixture.getJSONObject("expected_msg")

        assertEquals(expected.getString("type_url"), msg.typeUrl)
        assertEquals(expected.getString("creator"), msg.creator)
        assertEquals(expected.getString("proof_hex"), msg.payload.proofHex)
        assertEquals(expected.getString("root_hex"), msg.payload.rootHex)
        assertEquals(expected.getString("nullifier_hex"), msg.payload.nullifierHex)
        assertEquals(expected.getString("amount"), msg.payload.amount)
        assertEquals(expected.getString("recipient"), msg.payload.recipient)
        assertEquals(expected.getString("chain_id"), msg.payload.chainId)
        assertEquals(expected.getLong("expires_at_unix"), msg.payload.expiresAtUnix)
    }

    @Test
    fun proverHttpContractMatchesAndroidClientRoutesAndHeaders() = runSuspend {
        val fixture = fixtureJson("conformance/privacy_prover_http_api_contract.json")
        val depositFixture = fixtureJson("conformance/privacy_deposit_prover_contract.json")
        val transferPayload = transferPayload()
        val withdrawPayload = withdrawPayload()
        val batchPayload = batchTransferPayload()
        val depositPayload = depositFixture.getJSONObject("canonical_positive_request").getJSONObject("payload")
        val depositRequest = DepositProverRequest(
            commitment = Bytes32.fromHex(depositPayload.getString("note_commitment_hex")),
            amount = BaseUnits.parse(depositPayload.getString("amount")),
            assetId = AssetId("uclair"),
            randomness = Bytes32.fromHex(depositPayload.getString("randomness_hex")),
            receiverSpendPubKey = Hex.decode(depositPayload.getString("receiver_spend_pubkey_hex")),
            receiverViewPubKey = Hex.decode(depositPayload.getString("receiver_view_pubkey_hex"))
        )
        val captures = mutableListOf<TransportCapture>()
        val transport = object : ProverHttpTransport {
            override suspend fun postJson(
                url: String,
                body: String,
                headers: Map<String, String>,
                timeoutMillis: Long
            ): String {
                captures += TransportCapture(url = url, body = body, headers = headers, timeoutMillis = timeoutMillis)
                val path = URI(url).path
                val payloadJson = JSONObject(body).getJSONObject("payload")
                return when (path) {
                    fixture.getJSONObject("deposit_route").getString("path") -> {
                        val proofHex = Hex.encode(canonicalDepositProofBytes())
                        val commitmentHex = payloadJson.getString("note_commitment_hex")
                        """
                        {
                          "version": "v1",
                          "proof": {
                            "version": "v1",
                            "note_commitment_hex": "$commitmentHex",
                            "proof_hex": "$proofHex"
                          }
                        }
                        """.trimIndent()
                    }
                    fixture.getJSONObject("batch_transfer_route").getString("path") -> {
                        val payloadHash = payloadJson.getString("payload_hash")
                        val proof = String(
                            org.bouncycastle.util.encoders.Base64.encode(canonicalDepositProofBytes()),
                            Charsets.US_ASCII
                        )
                        """
                        {
                          "version": "v1",
                          "proof": {
                            "version": "${ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION}",
                            "request_payload_hash": "$payloadHash",
                            "proof": "$proof",
                            "circuit_set_id": "${ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID}",
                            "artifact_checksum": "sha256:abc"
                          }
                        }
                        """.trimIndent()
                    }
                    else -> {
                        val payloadHash = payloadJson.getString("payload_hash")
                        val proofHex = Hex.encode(canonicalDepositProofBytes())
                        val route = if (path.endsWith("/transfer")) {
                            fixture.getJSONObject("transfer_route")
                        } else {
                            fixture.getJSONObject("withdraw_route")
                        }
                        """
                        {
                          "version": "${route.getString("response_version")}",
                          "proof": {
                            "version": "${route.getString("response_version")}",
                            "payload_hash": "$payloadHash",
                            "proof_hex": "$proofHex"
                          }
                        }
                        """.trimIndent()
                    }
                }
            }
        }

        val client = HttpClairveilProverClient(
            baseUrl = "http://127.0.0.1:8080",
            transport = transport
        )
        val transferProof = client.proveTransfer(TransferProverRequest(payload = transferPayload))
        val withdrawProof = client.proveWithdraw(WithdrawProverRequest(payload = withdrawPayload))
        val depositProof = client.proveDeposit(depositRequest)
        val batchProof = client.proveBatchTransfer(BatchTransferProverRequest(payload = batchPayload))

        assertEquals("application/json", fixture.getString("content_type"))
        assertEquals(fixture.getJSONObject("transfer_route").getString("response_version"), transferProof.responseVersion)
        assertEquals(fixture.getJSONObject("withdraw_route").getString("response_version"), withdrawProof.responseVersion)
        assertEquals(depositRequest.commitment, depositProof.noteCommitment)
        assertEquals(batchPayload.payloadHash, batchProof.requestPayloadHash)
        assertEquals(4, captures.size)

        val transferCapture = captures[0]
        assertEquals(fixture.getJSONObject("transfer_route").getString("path"), URI(transferCapture.url).path)
        assertEquals(
            fixture.getJSONObject("transfer_route").getString("request_version"),
            JSONObject(transferCapture.body).getString("version")
        )
        assertTrue(transferCapture.headers.isEmpty())

        val withdrawCapture = captures[1]
        assertEquals(fixture.getJSONObject("withdraw_route").getString("path"), URI(withdrawCapture.url).path)
        assertEquals(
            fixture.getJSONObject("withdraw_route").getString("request_version"),
            JSONObject(withdrawCapture.body).getString("version")
        )
        assertTrue(withdrawCapture.headers.isEmpty())

        val depositCapture = captures[2]
        val depositCapturePayload = JSONObject(depositCapture.body).getJSONObject("payload")
        assertEquals(fixture.getJSONObject("deposit_route").getString("path"), URI(depositCapture.url).path)
        assertEquals(
            fixture.getJSONObject("deposit_route").getString("request_version"),
            JSONObject(depositCapture.body).getString("version")
        )
        assertEquals(depositPayload.getString("version"), depositCapturePayload.getString("version"))
        assertEquals(depositPayload.getString("asset_id_hex"), depositCapturePayload.getString("asset_id_hex"))
        assertEquals(depositPayload.getString("note_commitment_hex"), depositCapturePayload.getString("note_commitment_hex"))
        assertFalse(depositCapture.body.contains("assignment"))
        assertFalse(depositCapture.body.contains("asset_denom"))
        assertTrue(depositCapture.headers.isEmpty())

        val batchCapture = captures[3]
        assertEquals(fixture.getJSONObject("batch_transfer_route").getString("path"), URI(batchCapture.url).path)
        assertEquals(
            fixture.getJSONObject("batch_transfer_route").getString("request_version"),
            JSONObject(batchCapture.body).getString("version")
        )
        assertTrue(batchCapture.headers.isEmpty())

        assertEquals(
            listOf(
                "invalid_request",
                "method_not_allowed",
                "not_found",
                "unauthorized",
                "unavailable",
                "proof_failed",
                "busy"
            ),
            fixture
                .getJSONObject("common_policy")
                .getJSONObject("error_response")
                .getJSONArray("mappings")
                .let { mappings -> List(mappings.length()) { index -> mappings.getJSONObject(index).getString("code") } }
        )
        assertEquals("v1", fixture.getJSONObject("common_policy").getJSONObject("error_response").getString("version"))

        val mutation = depositFixture
            .getJSONObject("negative_vectors")
            .getJSONObject("field_mutation_commitment_mismatch")
        assertEquals("payload.amount", mutation.getString("field"))
        val error = assertThrows(IllegalArgumentException::class.java) {
            depositRequest.copy(amount = BaseUnits.parse(mutation.getString("mutated_value")))
        }
        assertTrue(error.message.orEmpty().contains(mutation.getString("expected_error_contains"), ignoreCase = true))
    }

    private fun assertRootSeedAndIdentity(rootFixture: JSONObject, identityFixture: JSONObject): PrivacyMaterial {
        val address = rootFixture.getString("address")
        val transparentPubKey = Hex.decode(rootFixture.getString("transparent_pubkey_hex"))
        val signature = Hex.decode(rootFixture.getString("signature_hex"))
        val signingMessage = ClairveilCore.buildRootSigningMessage(address, transparentPubKey)
        val rootSeed = ClairveilCore.computeRootSeed(address, transparentPubKey, signature)
        val material = core.derivePrivacyMaterial(RootSeed.fromBytes(rootSeed))

        assertEquals(rootFixture.getString("signing_message_hex"), Hex.encode(signingMessage))
        assertEquals(rootFixture.getString("root_seed_hex"), Hex.encode(rootSeed))
        assertEquals(identityFixture.getString("spend_scalar_hex"), material.spendKey.toHex())
        assertEquals(identityFixture.getString("view_scalar_hex"), material.viewKey.toHex())
        assertEquals(identityFixture.getString("disclosure_scalar_hex"), material.disclosureKey.toHex())
        assertEquals(identityFixture.getString("spend_pubkey_hex"), material.spendPublicKey!!.compressed.toHex())
        assertEquals(identityFixture.getString("view_pubkey_hex"), material.viewPublicKey!!.compressed.toHex())
        assertEquals(identityFixture.getString("disclosure_pubkey_hex"), material.disclosurePublicKey!!.compressed.toHex())
        assertEquals(identityFixture.getString("shielded_address"), material.shieldedAddress.encoded)
        return material
    }

    private fun materialFromRootFixture(rootFixture: JSONObject): PrivacyMaterial {
        val address = rootFixture.getString("address")
        val transparentPubKey = Hex.decode(rootFixture.getString("transparent_pubkey_hex"))
        val signature = Hex.decode(rootFixture.getString("signature_hex"))
        return core.derivePrivacyMaterial(
            RootSeed.fromBytes(ClairveilCore.computeRootSeed(address, transparentPubKey, signature))
        )
    }

    private fun transferPayload(): TransferPayload {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        return core.buildTransferPayload(
            inputs = listOf(spendableNote(material, 7), spendableNote(material, 3)),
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
            userDisclosureOptions = TransferDisclosureOptions.recipientEncrypted(
                policy = TransferDisclosurePolicy.AMOUNT_FROM_TO,
                targetPubKey = material.disclosurePublicKey!!.compressed.toByteArray()
            )
        )
    }

    private fun withdrawPayload(): WithdrawPayload {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        val note = core.createNote(
            assetId = AssetId("uclair"),
            amount = BaseUnits.of(10),
            recipient = material.shieldedAddress,
            memo = "withdraw"
        )
        return WithdrawPayload(
            root = Bytes32.from(ByteArray(Bytes32.SIZE) { 2 }),
            input = io.clairveil.core.TransferInput(
                assetId = AssetId("uclair"),
                amount = BaseUnits.of(10),
                commitment = core.noteCommitment(note),
                nullifier = core.nullifier(note, material),
                merklePath = MerklePath(
                    root = Bytes32.from(ByteArray(Bytes32.SIZE) { 2 }),
                    siblings = listOf(Bytes32.from(ByteArray(Bytes32.SIZE) { 3 })),
                    leafIndex = 0,
                    pathHelper = listOf(0)
                ),
                note = note
            ),
            transparentRecipient = "clair1qgpqyqszqgpqyqszqgpqyqszqgpqyqsz378u48",
            assetDenom = "uclair",
            chainId = "clairveil-local-1",
            expiresAtUnix = 4_102_448_400L
        )
    }

    private fun batchTransferPayload(): io.clairveil.core.PreparedBatchTransferPayload {
        val material = core.derivePrivacyMaterial(seed(), context = "test-chain")
        return core.buildBatchTransferPayload(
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

    private fun batchSpendableNote(material: PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        return SpendableNote(
            note = note,
            commitment = core.noteCommitment(note),
            merklePath = MerklePath(
                root = Bytes32.from(ByteArray(Bytes32.SIZE) { 9 }),
                siblings = List(32) { Bytes32.from(ByteArray(Bytes32.SIZE) { (10 + it).toByte() }) },
                leafIndex = 0,
                pathHelper = List(32) { 0 }
            ),
            nullifier = core.nullifier(note, material)
        )
    }

    private fun assertRecoveredNote(
        expected: JSONObject,
        scan: io.clairveil.core.NoteScanResult,
        material: PrivacyMaterial
    ) {
        assertEquals(1, scan.recoveredNotes.size)
        val recovered = scan.recoveredNotes.single()
        assertEquals(expected.getString("tx_hash"), recovered.source.txHash)
        assertEquals(expected.getLong("height"), recovered.source.height)
        assertEquals(expected.getString("nullifier"), core.nullifier(recovered.note, material).toHex())
        assertEquals(expected.getString("amount"), recovered.note.amount.value.toString())
        assertEquals(expected.getString("asset_denom"), recovered.note.assetId.value)
        assertEquals(expected.getString("receiver_shielded_address"), recovered.note.recipient.encoded)
    }

    private fun fixtureJson(path: String): JSONObject =
        JSONObject(
            checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) {
                "Missing test resource: $path"
            }.bufferedReader().use { it.readText() }
        )

    private fun jsonStringList(array: org.json.JSONArray): List<String> =
        List(array.length()) { index -> array.getString(index) }

    private fun expectedPolicyLabels(): List<String> = listOf(
        "all-private",
        "amount",
        "to",
        "amount-to",
        "from",
        "amount-from",
        "from-to",
        "amount-from-to"
    )

    private fun expectedModeLabels(): List<String> = listOf(
        "none",
        "public",
        "recipient-encrypted"
    )

    private fun <T> runSuspend(block: suspend () -> T): T {
        var result: Result<T>? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(outcome: Result<T>) {
                    result = outcome
                }
            }
        )
        return result!!.getOrThrow()
    }

    private fun seed(): RootSeed = RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() })

    private data class TransportCapture(
        val url: String,
        val body: String,
        val headers: Map<String, String>,
        val timeoutMillis: Long
    )
}
