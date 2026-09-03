package io.clairveil.cosmos

import io.clairveil.core.AssetId
import io.clairveil.core.BaseUnits
import io.clairveil.core.Bytes32
import io.clairveil.core.ClairveilCore
import io.clairveil.core.ClairveilErrorCode
import io.clairveil.core.ClairveilException
import io.clairveil.core.ClairveilProtocol
import io.clairveil.core.DisclosurePlane
import io.clairveil.core.Hex
import io.clairveil.core.MerklePath
import io.clairveil.core.NormalizedPrivacyEvent
import io.clairveil.core.NullifierUsage
import io.clairveil.core.PrivacyScanCursorV1
import io.clairveil.core.RootSeed
import io.clairveil.core.SpendableNote
import io.clairveil.core.TransferDisclosureOptions
import io.clairveil.core.TransferDisclosurePolicy
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

class HttpClairveilCosmosApiTest {
    @Test
    fun treeStateWithoutHeightDoesNotUseLeafCountAsSnapshotHeight() = runSuspend {
        val root = "11".repeat(32)
        val transport =
            object : CosmosHttpTransport {
                override suspend fun get(url: String, timeoutMillis: Long): String =
                    if (url.endsWith("/tree_state")) {
                        """{"root":"$root","leaf_count":"5","depth":32,"initialized":true}"""
                    } else {
                        "{}"
                    }

                override suspend fun postJson(
                    url: String,
                    body: String,
                    timeoutMillis: Long
                ): String = error("Unexpected POST")
            }
        val api =
            HttpClairveilCosmosApi(
                config = ClairveilCosmosConfig(restEndpoint = "https://example.invalid"),
                transport = transport
            )

        val tree = requireNotNull(api.getChainReport().treeState)

        assertEquals(0L, tree.height)
        assertEquals(5L, tree.leafCount)
    }

    @Test
    fun broadcastWaitsForCommittedTransactionResult() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"tx_response":{"txhash":"ABC123","height":"0","code":0}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"tx_response":{"txhash":"ABC123","height":"12","code":0}}""")
        )
        server.start()
        try {
            val api =
                HttpClairveilCosmosApi(
                    ClairveilCosmosConfig(restEndpoint = server.url("/").toString()),
                    timeoutMillis = 2_000
                )

            val result = api.broadcastTx(byteArrayOf(1, 2, 3))

            assertEquals(12L, result.height)
            val broadcast = server.takeRequest()
            assertTrue(broadcast.body.readUtf8().contains("BROADCAST_MODE_SYNC"))
            assertEquals("/cosmos/tx/v1beta1/txs/ABC123", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun merklePathPadsShortFieldElementsToBytes32() = runSuspend {
        val shortRoot = "4facc0b7a9aa8294d7f698b9bfaa804ab22c2127d406bb91224526bd567b23"
        val root = "00$shortRoot"
        val fullSibling = "2c871b3e2ada2276e1a23a0c88db4b2b6e6f188e5d97da4e3c173f1861377e95"
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "path": ["00", "0f", "$fullSibling"],
                      "path_helper": [0, 1, 0],
                      "root": "$shortRoot"
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"found": true, "leaf_index": "7"}""")
        )
        server.start()
        try {
            val api = HttpClairveilCosmosApi(
                ClairveilCosmosConfig(
                    restEndpoint = server.url("/").toString(),
                    chainId = "test-chain",
                    accountPrefix = "test",
                    shieldedAddressPrefix = "clairs",
                    denom = "aokrw",
                    displayExponent = 18
                )
            )

            val path = api.getMerklePath(Bytes32.fromHex("22f002df560b8a5d57157194b4cee1d2737e14d8ca4620acf173081a59ad6cc8"))

            assertEquals(root, path.root.toHex())
            assertEquals(7L, path.leafIndex)
            assertEquals(List(32) { 0.toByte() }, path.siblings[0].toByteArray().toList())
            assertEquals("0".repeat(63) + "f", path.siblings[1].toHex())
            assertEquals(fullSibling, path.siblings[2].toHex())
            assertEquals(listOf(0, 1, 0), path.pathHelper)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun eventsRequestIncludesWithdrawAndParsesWithdrawNullifier() = runSuspend {
        val nullifier = "18bb070740c78deb7f2ad3b966618a19765d2b514db851ec16dd6c8dd1bcf0f0"
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "events": [
                        {
                          "type": "withdraw",
                          "height": "12",
                          "tx_hash": "0xwithdraw",
                          "attributes": [
                            { "key": "nullifier", "value": "$nullifier" }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val api = HttpClairveilCosmosApi(
                ClairveilCosmosConfig(
                    restEndpoint = server.url("/").toString(),
                    chainId = "test-chain",
                    accountPrefix = "test",
                    shieldedAddressPrefix = "clairs",
                    denom = "aokrw",
                    displayExponent = 18
                )
            )

            val page = api.getEvents(CosmosScanCursor(height = 0, limit = 50))
            val request = server.takeRequest()

            assertTrue(request.requestUrl?.queryParameterValues("event_types").orEmpty().contains("withdraw"))
            val event = page.events.single() as NormalizedPrivacyEvent.ShieldedTransfer
            assertEquals(12L, event.heightOrBlock)
            assertEquals("0xwithdraw", event.txHash)
            assertEquals(Bytes32.fromHex(nullifier), event.nullifiers.single())
            assertTrue(event.commitments.isEmpty())
            assertTrue(event.encryptedNotes.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun scanEventsRequestUsesHeightSequenceAndParsesProjection() = runSuspend {
        val commitment = "11".repeat(32)
        val encryptedNote = Hex.encode(ByteArray(40) { 7 })
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "events": [
                        {
                          "sequence": "4",
                          "height": "11",
                          "tx_hash_hex": "0xscan",
                          "event_type": "deposit",
                          "outputs": [
                            {
                              "output_index": 0,
                              "commitment_hex": "$commitment",
                              "encrypted_note_hex": "$encryptedNote",
                              "view_tag_hex": "13eb",
                              "leaf_index_found": true,
                              "leaf_index": "9"
                            }
                          ],
                          "nullifier_hexes": []
                        }
                      ],
                      "next_height": "11",
                      "next_sequence": "4",
                      "limit": "50",
                      "has_more": false,
                      "scan_format_version": 1,
                      "view_tag_version": 1
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val api = testApi(server)

            val page = api.getScanEvents(
                CosmosScanCursor(
                    height = 10,
                    sequence = 3,
                    limit = 50,
                    eventTypes = listOf("deposit")
                )
            )
            val request = server.takeRequest()

            assertEquals("/clairveil/privacy/v1/scan_events", request.requestUrl?.encodedPath)
            assertEquals("10", request.requestUrl?.queryParameter("after_height"))
            assertEquals("3", request.requestUrl?.queryParameter("after_sequence"))
            assertEquals(listOf("deposit"), request.requestUrl?.queryParameterValues("event_types"))
            assertEquals(11L, page.nextCursor.heightOrBlock)
            assertEquals(4L, page.nextCursor.sequence)
            assertEquals(50, page.limit)
            assertEquals(2, page.events.single().outputs.single().viewTag?.size)
            assertEquals(9L, page.events.single().outputs.single().leafIndex)

            val normalized = page.toScanPage().events.single() as NormalizedPrivacyEvent.Deposit
            assertEquals(11L, normalized.heightOrBlock)
            assertEquals("0xscan", normalized.txHash)
            assertEquals(Bytes32.fromHex(commitment), normalized.commitment)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun scanEventsRejectsUnsupportedProjectionVersion() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "events": [],
                      "next_height": "0",
                      "next_sequence": "0",
                      "limit": "50",
                      "has_more": false,
                      "scan_format_version": 2,
                      "view_tag_version": 1
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val error = assertThrows(ClairveilException::class.java) {
                runSuspend { testApi(server).getScanEvents(CosmosScanCursor(limit = 50)) }
            }

            assertEquals(ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT, error.code)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun privacyScanPostsCursorAndParsesTypedOutput() = runSuspend {
        val commitment = ByteArray(Bytes32.SIZE) { 0x11 }
        val txHash = ByteArray(Bytes32.SIZE) { 0x22 }
        val encryptedNote = encryptedEnvelope(kind = 1, ciphertextSize = 378)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "summaries": [
                        {
                          "global_sequence": "8",
                          "height": "12",
                          "tx_hash": "${b64(txHash)}",
                          "event_type": "deposit",
                          "output_count": 1,
                          "circuit_set_id": "privacy-note-v1",
                          "payload_version": "privacy-fixed-v1",
                          "scan_schema_version": "${ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION}"
                        }
                      ],
                      "outputs": [
                        {
                          "global_sequence": "8",
                          "height": "12",
                          "output_index": 0,
                          "commitment": "${b64(commitment)}",
                          "encrypted_note": "${b64(encryptedNote)}",
                          "leaf_index_found": true,
                          "leaf_index": "3",
                          "circuit_set_id": "privacy-note-v1",
                          "payload_version": "privacy-fixed-v1",
                          "tx_hash": "${b64(txHash)}",
                          "event_type": "deposit",
                          "scan_schema_version": "${ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION}"
                        }
                      ],
                      "next_cursor": {
                        "height": "12",
                        "global_sequence": "8",
                        "output_index": 0
                      },
                      "has_more": false,
                      "output_limit": 32,
                      "event_limit": 16,
                      "max_encoded_bytes": "4096",
                      "scanned_event_count": 1,
                      "encoded_bytes": "512",
                      "scan_schema_version": "${ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION}"
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val api = testApi(server)

            val page = api.getPrivacyScan(
                PrivacyScanCursorV1(
                    chainId = "test-chain",
                    height = 10,
                    globalSequence = 7,
                    outputIndex = 1,
                    outputLimit = 32,
                    eventLimit = 16,
                    maxEncodedBytes = 4096,
                    eventTypes = listOf("deposit", "batch_transfer")
                )
            )
            val request = server.takeRequest()
            val body = request.body.readUtf8()

            assertEquals("/clairveil/privacy/v1/privacy_scan", request.requestUrl?.encodedPath)
            assertTrue(body.contains(""""height":10"""))
            assertTrue(body.contains(""""global_sequence":7"""))
            assertTrue(body.contains(""""output_index":1"""))
            assertTrue(body.contains(""""event_types":["deposit","batch_transfer"]"""))
            assertEquals(12L, page.nextCursor.height)
            assertEquals(8L, page.nextCursor.globalSequence)
            assertEquals(0, page.nextCursor.outputIndex)
            assertEquals(1, page.summaries.single().outputCount)
            assertEquals(Bytes32.from(commitment), page.outputs.single().commitment)
            assertEquals(3L, page.outputs.single().leafIndex)
            assertEquals(ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, page.scanSchemaVersion)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun privacyScanRejectsUnsupportedSchemaVersion() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "summaries": [],
                      "outputs": [],
                      "next_cursor": { "height": "0", "global_sequence": "0", "output_index": 0 },
                      "has_more": false,
                      "scan_schema_version": "privacy-scan-v3"
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val error = assertThrows(ClairveilException::class.java) {
                runSuspend { testApi(server).getPrivacyScan(PrivacyScanCursorV1(chainId = "test-chain")) }
            }

            assertEquals(ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT, error.code)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun privacyScanRejectsRegressedEmptyNextCursor() = runSuspend {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "summaries": [],
                      "outputs": [],
                      "next_cursor": {},
                      "has_more": false,
                      "scan_schema_version": "${ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION}"
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val error = assertThrows(ClairveilException::class.java) {
                runSuspend {
                    testApi(server).getPrivacyScan(
                        PrivacyScanCursorV1(chainId = "test-chain", height = 12, globalSequence = 8)
                    )
                }
            }

            assertEquals(ClairveilErrorCode.MALFORMED_RESPONSE, error.code)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun privacyQueriesUseTypedRestEndpoints() = runSuspend {
        val firstNullifier = "11".repeat(32)
        val secondNullifier = "22".repeat(32)
        val missingNullifier = "44".repeat(32)
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"found":true,"leaf_index":"9"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "statuses": [
                        { "nullifier": "$firstNullifier", "used": true },
                        { "nullifier": "$secondNullifier", "used": false }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"audit_master_pubkey_hex":"${"33".repeat(32)}"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "payload_version": "v4",
                      "audit_disclosure_required": true,
                      "supported_user_policies": ["all-private", "amount"],
                      "supported_user_modes": ["public", "recipient-encrypted"]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "schema_version": "v1",
                      "active_set_id": "local",
                      "curve": "bn254",
                      "manifest_file": "manifest.json",
                      "manifest_available": true,
                      "checksum_source": "manifest",
                      "generated_at": "2026-01-01T00:00:00Z",
                      "artifacts": [
                        {
                          "circuit_id": "transfer",
                          "artifact_type": "vk",
                          "filename": "transfer_vk.bin",
                          "checksum_env": "TRANSFER_VK_SHA256",
                          "sha256": "abcd"
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "denom": "utest",
                      "module_balance": "7utest",
                      "total_deposited": "10utest",
                      "total_withdrawn": "3utest",
                      "expected_module_balance": "7utest",
                      "invariant_holds": true
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val api = testApi(server)

            assertEquals(9L, api.getCommitmentInfo(Bytes32.fromHex("aa".repeat(32))).leafIndex)
            val statuses = api.checkNullifiers(
                listOf(
                    Bytes32.fromHex(firstNullifier),
                    Bytes32.fromHex(secondNullifier),
                    Bytes32.fromHex(missingNullifier)
                )
            )
            val audit = api.getAuditConfig()
            val disclosure = api.getDisclosureConfig()
            val circuit = api.getCircuitConfig()
            val reserve = api.getReserve("utest")

            assertEquals("/clairveil/privacy/v1/commitment/${"aa".repeat(32)}", server.takeRequest().path)
            val nullifierRequest = server.takeRequest()
            assertEquals("/clairveil/privacy/v1/nullifiers", nullifierRequest.path)
            assertTrue(nullifierRequest.body.readUtf8().contains(firstNullifier))
            assertTrue(statuses.first().used)
            assertEquals(NullifierUsage.SPENT, statuses[0].usage)
            assertEquals(NullifierUsage.VERIFIED_UNSPENT, statuses[1].usage)
            assertEquals(NullifierUsage.UNKNOWN, statuses[2].usage)
            assertEquals("33".repeat(32), audit.auditMasterPubKeyHex)
            assertEquals("v4", disclosure.payloadVersion)
            assertEquals("local", circuit.activeSetId)
            assertEquals("transfer", circuit.artifacts.single().circuitId)
            assertEquals("7utest", reserve.moduleBalance)
            assertTrue(reserve.invariantHolds)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun malformedOrConflictingNullifierStatusesFailClosedAsUnknown() = runSuspend {
        val conflictingNullifier = "11".repeat(32)
        val malformedNullifier = "22".repeat(32)
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "statuses": [
                        { "nullifier": "$conflictingNullifier", "used": true },
                        { "nullifier": "$conflictingNullifier", "used": false },
                        { "nullifier": "$malformedNullifier", "used": "not-a-bool" }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val statuses = testApi(server).checkNullifiers(
                listOf(
                    Bytes32.fromHex(conflictingNullifier),
                    Bytes32.fromHex(malformedNullifier)
                )
            )

            assertEquals(NullifierUsage.UNKNOWN, statuses[0].usage)
            assertEquals(NullifierUsage.UNKNOWN, statuses[1].usage)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cosmosClientFallsBackToLegacyEventsWhenScanEventsIsUnavailable() = runSuspend {
        val nullifier = "18bb070740c78deb7f2ad3b966618a19765d2b514db851ec16dd6c8dd1bcf0f0"
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"not found"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "events": [
                        {
                          "type": "withdraw",
                          "height": "12",
                          "tx_hash": "0xwithdraw",
                          "attributes": [
                            { "key": "nullifier", "value": "$nullifier" }
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val client = ClairveilCosmosClient(
                config = testConfig(server),
                api = testApi(server),
                signer = FakeCosmosSigner
            )

            val page = client.scanEvents(io.clairveil.core.ScanCursor(chainId = "test-chain", limit = 50))
            val scanRequest = server.takeRequest()
            val legacyRequest = server.takeRequest()

            assertEquals("/clairveil/privacy/v1/scan_events", scanRequest.requestUrl?.encodedPath)
            assertEquals("/clairveil/privacy/v1/events", legacyRequest.requestUrl?.encodedPath)
            val event = page.events.single() as NormalizedPrivacyEvent.ShieldedTransfer
            assertEquals(Bytes32.fromHex(nullifier), event.nullifiers.single())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cosmosAccountAddressMatchesClairveilCliKeyringAddress() {
        val alicePubKey = Base64.getDecoder().decode("Aq5bWo/BotpqXOxBD62lzmsgiPSxlkIUpR+AcoPPWeLB")

        val address = ClairveilCosmosAccounts.accountAddressFromPublicKey(alicePubKey, "clair")

        assertEquals("clair18pxslkzsf8gdns3t42w6mpjyj97vz79rq94mkq", address)
    }

    @Test
    fun transferEventsPreserveDisclosurePayloadsForHistoryVerification() = runSuspend {
        val core = ClairveilCore()
        val sender = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { it.toByte() }), context = "test-chain")
        val recipient = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { (it + 9).toByte() }), context = "test-chain")
        val auditor = core.derivePrivacyMaterial(RootSeed.fromBytes(ByteArray(Bytes32.SIZE) { (it + 17).toByte() }), context = "test-chain")
        val payload = core.buildTransferPayload(
            inputs = listOf(spendableNote(core, sender, 9), spendableNote(core, sender, 5)),
            outputNotes = listOf(core.createNote(AssetId("uclair"), BaseUnits.of(7), recipient.shieldedAddress, "recipient")),
            material = sender,
            root = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
            creator = "clair1qypqxpq9qcrsszg2pvxq6rs0zqg3yyc5l7lrmx",
            assetDenom = "uclair",
            auditDisclosureTargetPubKey = auditor.disclosurePublicKey!!.compressed.toByteArray(),
            userDisclosureOptions = TransferDisclosureOptions.publicDisclosure(TransferDisclosurePolicy.AMOUNT_TO)
        )
        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"events":[{"type":"shielded_transfer","height":"22","tx_hash":"0xtransfer","attributes":[
                  {"key":"nullifier_1","value":"${payload.inputs[0].nullifier.toHex()}"},
                  {"key":"nullifier_2","value":"${payload.inputs[1].nullifier.toHex()}"},
                  {"key":"commitment_1","value":"${payload.outputs[0].commitment.toHex()}"},
                  {"key":"commitment_2","value":"${payload.outputs[1].commitment.toHex()}"},
                  {"key":"user_privacy_policy","value":"${payload.userPrivacyPolicy}"},
                  {"key":"user_disclosure_mode","value":"USER_DISCLOSURE_MODE_PUBLIC"},
                  {"key":"user_disclosure_digest","value":"${payload.preparedUserDisclosure.digest!!.toHex()}"},
                  {"key":"user_disclosure_payload","value":"${Hex.encode(payload.preparedUserDisclosure.payload)}"},
                  {"key":"audit_disclosure_digest","value":"${payload.preparedAuditDisclosure.digest!!.toHex()}"},
                  {"key":"audit_disclosure_target_pubkey","value":"${Hex.encode(payload.preparedAuditDisclosure.targetPubKey)}"},
                  {"key":"audit_disclosure_payload","value":"${Hex.encode(payload.preparedAuditDisclosure.payload)}"},
                  {"key":"self_view_disclosure_digest","value":"${payload.preparedSelfViewDisclosure.digest!!.toHex()}"},
                  {"key":"self_view_disclosure_payload","value":"${Hex.encode(payload.preparedSelfViewDisclosure.payload)}"}
                ]}]}
                """.trimIndent()
            )
        )
        server.start()
        try {
            val event = testApi(server).getEvents(CosmosScanCursor(height = 0, limit = 50))
                .events.single() as NormalizedPrivacyEvent.ShieldedTransfer
            assertEquals(payload.userPrivacyPolicy, event.userPrivacyPolicy)
            assertEquals(payload.userDisclosureMode, event.userDisclosureMode)
            assertTrue(core.decodeTransferDisclosure(event, DisclosurePlane.USER).verification.verified)
            assertTrue(core.decodeTransferDisclosure(event, DisclosurePlane.AUDIT, auditor.disclosureKey).verification.verified)
            assertTrue(core.decodeTransferDisclosure(event, DisclosurePlane.SELF_VIEW, sender.disclosureKey).verification.verified)
        } finally {
            server.shutdown()
        }
    }

    private fun testApi(server: MockWebServer): HttpClairveilCosmosApi =
        HttpClairveilCosmosApi(testConfig(server))

    private fun testConfig(server: MockWebServer): ClairveilCosmosConfig =
        ClairveilCosmosConfig(
            restEndpoint = server.url("/").toString(),
            chainId = "test-chain",
            accountPrefix = "test",
            shieldedAddressPrefix = "clairs",
            denom = "aokrw",
            displayExponent = 18
        )

    private fun b64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    private fun encryptedEnvelope(kind: Int, ciphertextSize: Int): ByteArray {
        val header = ByteArray(20)
        MessageDigest.getInstance("SHA-256")
            .digest("clairveil.encrypted-envelope.v1".encodeToByteArray())
            .copyInto(header, endIndex = 16)
        header[17] = 1
        header[18] = kind.toByte()
        return header + ByteArray(ciphertextSize) { 7 }
    }

    private object FakeCosmosSigner : CosmosClairveilSigner {
        override suspend fun signDirect(signDocBytes: ByteArray): ByteArray = ByteArray(64)
        override suspend fun publicKey(): ByteArray = ByteArray(33)
        override suspend fun address(prefix: String): String = "$prefix${"1".repeat(39)}"
    }

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Any? = null
        block.startCoroutine(
            object : Continuation<T> {
                override val context = EmptyCoroutineContext

                override fun resumeWith(result: Result<T>) {
                    outcome = result
                }
            }
        )
        @Suppress("UNCHECKED_CAST")
        return (outcome as Result<T>).getOrThrow()
    }

    private fun spendableNote(core: ClairveilCore, material: io.clairveil.core.PrivacyMaterial, amount: Long): SpendableNote {
        val note = core.createNote(AssetId("uclair"), BaseUnits.of(amount), material.shieldedAddress)
        return SpendableNote(
            note = note,
            commitment = core.noteCommitment(note),
            merklePath = MerklePath(
                root = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
                siblings = listOf(Bytes32.from(ByteArray(Bytes32.SIZE) { 2 }), Bytes32.from(ByteArray(Bytes32.SIZE) { 3 })),
                leafIndex = 2,
                pathHelper = listOf(0, 1)
            )
        )
    }
}
