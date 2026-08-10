package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class ClairveilPublicModelContractTest {
    @Test
    fun exposesLatestProtocolVersions() {
        assertEquals("v0.4.0", ClairveilProtocol.CLAIRVEIL_COMPATIBILITY_BASELINE)
        assertEquals("v5", ClairveilProtocol.TRANSFER_PAYLOAD_VERSION)
        assertEquals("v2", ClairveilProtocol.WITHDRAW_PAYLOAD_VERSION)
        assertEquals("batch-transfer-payload-v1", ClairveilProtocol.BATCH_TRANSFER_PAYLOAD_VERSION)
        assertEquals("batch-transfer-proof-v1", ClairveilProtocol.BATCH_TRANSFER_PROOF_VERSION)
        assertEquals("privacy-fixed-v1", ClairveilProtocol.FIXED_PAYLOAD_VERSION)
        assertEquals("v4", ClairveilProtocol.DISCLOSURE_PAYLOAD_VERSION)
        assertEquals(1, ClairveilProtocol.SCAN_FORMAT_VERSION)
        assertEquals("privacy-scan-v2", ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION)
        assertEquals(1, ClairveilProtocol.VIEW_TAG_VERSION)
        assertEquals(2, ClairveilProtocol.VIEW_TAG_LENGTH)
        assertEquals("batch_transfer", ClairveilProtocol.EVENT_BATCH_TRANSFER)
    }

    @Test
    fun scanEventsPageRejectsUnsupportedVersions() {
        val cursor = ScanCursor(chainId = "clairveil-local-1", heightOrBlock = 7, sequence = 3)

        assertThrows(ClairveilException::class.java) {
            ScanEventsPage(
                events = emptyList(),
                nextCursor = cursor,
                limit = 50,
                hasMore = false,
                scanFormatVersion = ClairveilProtocol.SCAN_FORMAT_VERSION + 1
            )
        }

        assertThrows(ClairveilException::class.java) {
            ScanEventsPage(
                events = emptyList(),
                nextCursor = cursor,
                limit = 50,
                hasMore = false,
                viewTagVersion = ClairveilProtocol.VIEW_TAG_VERSION + 1
            )
        }
    }

    @Test
    fun privacyScanPageRejectsUnsupportedSchemaVersion() {
        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = emptyList(),
                outputs = emptyList(),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1"),
                hasMore = false,
                scanSchemaVersion = "privacy-scan-v3"
            )
        }
    }

    @Test
    fun privacyScanPageConvertsDepositEnvelopeToNormalizedEvent() {
        val commitment = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 })
        val page = PrivacyScanPageV2(
            summaries = listOf(
                PrivacyScanSummaryV2(
                    globalSequence = 8,
                    height = 12,
                    eventType = ClairveilProtocol.EVENT_DEPOSIT,
                    outputCount = 1
                )
            ),
            outputs = listOf(
                PrivacyScanOutputV2(
                    globalSequence = 8,
                    height = 12,
                    outputIndex = 0,
                    commitment = commitment,
                    encryptedNote = encryptedEnvelope(kind = 1, ciphertextSize = 378),
                    eventType = ClairveilProtocol.EVENT_DEPOSIT
                )
            ),
            nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 12, globalSequence = 8),
            hasMore = false
        )

        val event = page.toScanPage().events.single() as NormalizedPrivacyEvent.Deposit

        assertEquals(commitment, event.commitment)
        assertEquals(12L, event.heightOrBlock)
    }

    @Test
    fun privacyScanPageKeepsBatchTransferOutputEvidence() {
        val commitment = Bytes32.from(ByteArray(Bytes32.SIZE) { 2 })
        val userDigest = ByteArray(Bytes32.SIZE) { 3 }
        val fullDigest = ByteArray(Bytes32.SIZE) { 4 }
        val page = PrivacyScanPageV2(
            summaries = listOf(
                PrivacyScanSummaryV2(
                    globalSequence = 9,
                    height = 13,
                    eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER,
                    nullifiers = listOf(Bytes32.from(ByteArray(Bytes32.SIZE) { 5 })),
                    outputCount = 1,
                    auditKeyId = "audit-key.production-1",
                    auditKeyEpoch = 7
                )
            ),
            outputs = listOf(
                PrivacyScanOutputV2(
                    globalSequence = 9,
                    height = 13,
                    outputIndex = 0,
                    commitment = commitment,
                    ciphertext = encryptedEnvelope(kind = 2, ciphertextSize = 410),
                    viewTag = byteArrayOf(1, 2),
                    userPrivacyPolicy = TransferDisclosurePolicy.AMOUNT.wireValue,
                    userDisclosureMode = "recipient-encrypted",
                    userDisclosureDigest = userDigest,
                    userDisclosureTargetPubKey = ByteArray(Bytes32.SIZE) { 6 },
                    userDisclosurePayload = encryptedEnvelope(kind = 3, ciphertextSize = 452),
                    fullDisclosureDigest = fullDigest,
                    auditDisclosurePayload = encryptedEnvelope(kind = 4, ciphertextSize = 452),
                    selfViewDisclosurePayload = encryptedEnvelope(kind = 5, ciphertextSize = 452),
                    eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER
                )
            ),
            nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 13, globalSequence = 9),
            hasMore = false
        )

        val event = page.toScanPage().events.single() as NormalizedPrivacyEvent.BatchTransfer
        val output = event.outputs.single().messageOutput

        assertEquals(commitment, output.commitment)
        assertEquals(UserDisclosureMode.RECIPIENT_ENCRYPTED.wireValue, output.userDisclosureMode)
        assertEquals(Hex.encode(userDigest), Hex.encode(output.userDisclosureDigest))
        assertEquals(Hex.encode(fullDigest), Hex.encode(output.fullDisclosureDigest))
        assertEquals("audit-key.production-1", event.auditKeyId)
        assertEquals(7L, event.auditKeyEpoch)
    }

    @Test
    fun privacyScanAccumulatorWaitsForAllEventOutputsBeforeEmitting() {
        val accumulator = PrivacyScanPageAccumulator()
        val summary = PrivacyScanSummaryV2(
            globalSequence = 10,
            height = 14,
            eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER,
            nullifiers = listOf(Bytes32.from(ByteArray(Bytes32.SIZE) { 9 })),
            outputCount = 2
        )
        val first = privacyScanBatchOutput(globalSequence = 10, height = 14, outputIndex = 0, seed = 1)
        val second = privacyScanBatchOutput(globalSequence = 10, height = 14, outputIndex = 1, seed = 2)

        val firstPage = accumulator.accept(
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(first),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 14, globalSequence = 10),
                hasMore = true
            )
        )
        val secondPage = accumulator.accept(
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(second),
                nextCursor = PrivacyScanCursorV1(
                    chainId = "clairveil-local-1",
                    height = 14,
                    globalSequence = 10,
                    outputIndex = 1
                ),
                hasMore = false
            )
        )

        assertEquals(0, firstPage.events.size)
        val event = secondPage.events.single() as NormalizedPrivacyEvent.BatchTransfer
        assertEquals(2, event.outputs.size)
        assertEquals(0, event.outputs[0].outputIndex)
        assertEquals(1, event.outputs[1].outputIndex)
    }

    @Test
    fun privacyScanAccumulatorRejectsIncompleteFinalPage() {
        val accumulator = PrivacyScanPageAccumulator()

        assertThrows(ClairveilException::class.java) {
            accumulator.accept(
                PrivacyScanPageV2(
                    summaries = listOf(
                        PrivacyScanSummaryV2(
                            globalSequence = 11,
                            height = 15,
                            eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER,
                            outputCount = 2
                        )
                    ),
                    outputs = listOf(privacyScanBatchOutput(globalSequence = 11, height = 15, outputIndex = 0, seed = 3)),
                    nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 15, globalSequence = 11),
                    hasMore = false
                )
            )
        }
    }

    @Test
    fun privacyScanValidationRejectsOutputWithoutPageSummary() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = emptyList(),
                outputs = listOf(validDepositOutput()),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 12, globalSequence = 8),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationRejectsSkippedIncompleteEvent() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(validDepositSummary()),
                outputs = listOf(validDepositOutput()),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 13, globalSequence = 9),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationRejectsDepositDisclosureFields() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(validDepositSummary()),
                outputs = listOf(validDepositOutput().copy(fullDisclosureDigest = ByteArray(Bytes32.SIZE) { 2 })),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 12, globalSequence = 8),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationRejectsWithdrawWithoutNullifier() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(
                    PrivacyScanSummaryV2(
                        globalSequence = 8,
                        height = 12,
                        eventType = ClairveilProtocol.EVENT_WITHDRAW,
                        circuitSetId = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
                        payloadVersion = ClairveilProtocol.FIXED_PAYLOAD_VERSION
                    )
                ),
                outputs = emptyList(),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = 12, globalSequence = 8),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationRejectsNonCanonicalFieldElements() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")
        val summary = validStrictBatchSummary()

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary.copy(nullifiers = listOf(Bytes32.from(fieldBytes(GoClairveilCompat.fieldModulus))))),
                outputs = listOf(validAllPrivateBatchOutput(summary)),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = summary.height, globalSequence = summary.globalSequence),
                hasMore = false
            ).validateAfter(after)
        }

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(
                    validAllPrivateBatchOutput(summary).copy(
                        commitment = Bytes32.from(fieldBytes(GoClairveilCompat.fieldModulus))
                    )
                ),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = summary.height, globalSequence = summary.globalSequence),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationChecksPublicDisclosureMetadataAndDigest() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")
        val summary = validStrictBatchSummary()
        val output = validPublicBatchOutput(summary)

        PrivacyScanPageV2(
            summaries = listOf(summary),
            outputs = listOf(output),
            nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = summary.height, globalSequence = summary.globalSequence),
            hasMore = false
        ).validateAfter(after)

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(
                    output.copy(
                        userDisclosurePayload = publicBatchDisclosurePlaintext(
                            outputIndex = 1,
                            commitment = BigInteger.valueOf(31),
                            policy = TransferDisclosurePolicy.AMOUNT,
                            amount = BigInteger.valueOf(123),
                            assetId = BigInteger.ONE,
                            blinding = BigInteger.valueOf(77)
                        )
                    )
                ),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = summary.height, globalSequence = summary.globalSequence),
                hasMore = false
            ).validateAfter(after)
        }

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(output.copy(userDisclosureDigest = fieldBytes(BigInteger.valueOf(99)))),
                nextCursor = PrivacyScanCursorV1(chainId = "clairveil-local-1", height = summary.height, globalSequence = summary.globalSequence),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationRejectsTerminalOutputPrefix() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")
        val summary = validStrictBatchSummary(outputCount = 2)

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(validAllPrivateBatchOutput(summary, outputIndex = 0)),
                nextCursor = PrivacyScanCursorV1(
                    chainId = "clairveil-local-1",
                    height = summary.height,
                    globalSequence = summary.globalSequence,
                    outputIndex = 0
                ),
                hasMore = false
            ).validateAfter(after)
        }
    }

    @Test
    fun privacyScanValidationStateBindsBatchSelfViewAcrossPages() {
        val after = PrivacyScanCursorV1(chainId = "clairveil-local-1")
        val summary = validStrictBatchSummary(outputCount = 2)
        val state = PrivacyScanValidationStateV2()
        val firstCursor = PrivacyScanCursorV1(
            chainId = "clairveil-local-1",
            height = summary.height,
            globalSequence = summary.globalSequence,
            outputIndex = 0
        )

        PrivacyScanPageV2(
            summaries = listOf(summary),
            outputs = listOf(validAllPrivateBatchOutput(summary, outputIndex = 0, selfViewEnabled = true)),
            nextCursor = firstCursor,
            hasMore = true
        ).validateAfter(after, state)
        assertEquals(mapOf("${summary.height}/${summary.globalSequence}" to true), state.batchSelfViewByEvent)

        assertThrows(ClairveilException::class.java) {
            PrivacyScanPageV2(
                summaries = listOf(summary),
                outputs = listOf(validAllPrivateBatchOutput(summary, outputIndex = 1, selfViewEnabled = false)),
                nextCursor = PrivacyScanCursorV1(
                    chainId = "clairveil-local-1",
                    height = summary.height,
                    globalSequence = summary.globalSequence,
                    outputIndex = 1
                ),
                hasMore = false
            ).validateAfter(firstCursor, state)
        }

        PrivacyScanPageV2(
            summaries = listOf(summary),
            outputs = listOf(validAllPrivateBatchOutput(summary, outputIndex = 1, selfViewEnabled = true)),
            nextCursor = PrivacyScanCursorV1(
                chainId = "clairveil-local-1",
                height = summary.height,
                globalSequence = summary.globalSequence,
                outputIndex = 1
            ),
            hasMore = false
        ).validateAfter(firstCursor, state)
        assertEquals(emptyMap<String, Boolean>(), state.batchSelfViewByEvent)
    }

    @Test
    fun disclosureV4AmountFieldsMustTravelTogether() {
        assertThrows(ClairveilException::class.java) {
            DisclosureV4Payload(
                plane = DisclosurePlane.USER,
                policy = 1,
                outputIndex = 0,
                commitment = ZERO_BYTES32,
                amount = BaseUnits.of(1)
            )
        }
    }

    private companion object {
        val ZERO_BYTES32: Bytes32 = Bytes32.from(ByteArray(Bytes32.SIZE))

        fun encryptedEnvelope(kind: Int, ciphertextSize: Int): ByteArray {
            val header = ByteArray(20)
            CryptoPrimitives.sha256("clairveil.encrypted-envelope.v1".encodeToByteArray())
                .copyInto(header, endIndex = 16)
            header[17] = 1
            header[18] = kind.toByte()
            return header + ByteArray(ciphertextSize) { 7 }
        }

        fun privacyScanBatchOutput(
            globalSequence: Long,
            height: Long,
            outputIndex: Int,
            seed: Int
        ): PrivacyScanOutputV2 =
            PrivacyScanOutputV2(
                globalSequence = globalSequence,
                height = height,
                outputIndex = outputIndex,
                commitment = Bytes32.from(ByteArray(Bytes32.SIZE) { seed.toByte() }),
                ciphertext = encryptedEnvelope(kind = 2, ciphertextSize = 410),
                viewTag = byteArrayOf(1, seed.toByte()),
                userDisclosureMode = UserDisclosureMode.NONE.wireValue.toString(),
                fullDisclosureDigest = ByteArray(Bytes32.SIZE) { (seed + 10).toByte() },
                auditDisclosurePayload = encryptedEnvelope(kind = 4, ciphertextSize = 452),
                eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER
            )

        fun validDepositSummary(): PrivacyScanSummaryV2 =
            PrivacyScanSummaryV2(
                globalSequence = 8,
                height = 12,
                txHash = ByteArray(Bytes32.SIZE) { 4 },
                eventType = ClairveilProtocol.EVENT_DEPOSIT,
                outputCount = 1,
                circuitSetId = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
                payloadVersion = ClairveilProtocol.FIXED_PAYLOAD_VERSION
            )

        fun validDepositOutput(): PrivacyScanOutputV2 =
            PrivacyScanOutputV2(
                globalSequence = 8,
                height = 12,
                outputIndex = 0,
                commitment = Bytes32.from(ByteArray(Bytes32.SIZE) { 1 }),
                encryptedNote = encryptedEnvelope(kind = 1, ciphertextSize = 378),
                leafIndex = 3,
                leafIndexFound = true,
                circuitSetId = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
                payloadVersion = ClairveilProtocol.FIXED_PAYLOAD_VERSION,
                txHash = ByteArray(Bytes32.SIZE) { 4 },
                eventType = ClairveilProtocol.EVENT_DEPOSIT
            )

        fun validStrictBatchSummary(outputCount: Int = 1): PrivacyScanSummaryV2 =
            PrivacyScanSummaryV2(
                globalSequence = 12,
                height = 17,
                txHash = fieldBytes(BigInteger.valueOf(29)),
                eventType = ClairveilProtocol.EVENT_BATCH_TRANSFER,
                nullifiers = listOf(Bytes32.from(fieldBytes(BigInteger.valueOf(13)))),
                outputCount = outputCount,
                circuitSetId = ClairveilProtocol.ACTIVE_CIRCUIT_SET_ID,
                payloadVersion = ClairveilProtocol.FIXED_PAYLOAD_VERSION,
                auditKeyId = "audit-key-1",
                auditKeyEpoch = 1,
                auditTargetPubKey = canonicalPoint(23),
                effectId = fieldBytes(BigInteger.valueOf(19))
            )

        fun validAllPrivateBatchOutput(
            summary: PrivacyScanSummaryV2,
            outputIndex: Int = 0,
            selfViewEnabled: Boolean = false
        ): PrivacyScanOutputV2 =
            PrivacyScanOutputV2(
                globalSequence = summary.globalSequence,
                height = summary.height,
                outputIndex = outputIndex,
                effectId = summary.effectId,
                commitment = Bytes32.from(fieldBytes(BigInteger.valueOf(31 + outputIndex.toLong()))),
                ciphertext = encryptedEnvelope(kind = 2, ciphertextSize = 410),
                viewTag = byteArrayOf(1, outputIndex.toByte()),
                leafIndex = outputIndex.toLong(),
                leafIndexFound = true,
                userPrivacyPolicy = TransferDisclosurePolicy.ALL_PRIVATE.wireValue,
                userDisclosureMode = "USER_DISCLOSURE_MODE_NONE",
                fullDisclosureDigest = fieldBytes(BigInteger.valueOf(41 + outputIndex.toLong())),
                auditDisclosurePayload = encryptedEnvelope(kind = 4, ciphertextSize = 452),
                selfViewDisclosurePayload = if (selfViewEnabled) encryptedEnvelope(kind = 5, ciphertextSize = 452) else ByteArray(0),
                circuitSetId = summary.circuitSetId,
                payloadVersion = summary.payloadVersion,
                auditKeyId = summary.auditKeyId,
                auditKeyEpoch = summary.auditKeyEpoch,
                auditTargetPubKey = summary.auditTargetPubKey,
                txHash = summary.txHash,
                eventType = summary.eventType
            )

        fun validPublicBatchOutput(summary: PrivacyScanSummaryV2): PrivacyScanOutputV2 {
            val commitment = BigInteger.valueOf(31)
            val policy = TransferDisclosurePolicy.AMOUNT
            val amount = BigInteger.valueOf(123)
            val assetId = BigInteger.ONE
            val blinding = BigInteger.valueOf(77)
            val digest = BatchTransferContractsV1.userDisclosureDigest(
                outputIndex = 0,
                commitment = commitment,
                policy = policy,
                selectedAmount = amount,
                selectedFromSpendX = BigInteger.ZERO,
                selectedFromSpendY = BigInteger.ZERO,
                selectedFromViewX = BigInteger.ZERO,
                selectedFromViewY = BigInteger.ZERO,
                selectedToSpendX = BigInteger.ZERO,
                selectedToSpendY = BigInteger.ZERO,
                selectedToViewX = BigInteger.ZERO,
                selectedToViewY = BigInteger.ZERO,
                assetId = assetId,
                blinding = blinding
            )
            return validAllPrivateBatchOutput(summary).copy(
                userPrivacyPolicy = policy.wireValue,
                userDisclosureMode = "USER_DISCLOSURE_MODE_PUBLIC",
                userDisclosureDigest = GoClairveilCompat.canonicalBytes(digest),
                userDisclosurePayload = publicBatchDisclosurePlaintext(
                    outputIndex = 0,
                    commitment = commitment,
                    policy = policy,
                    amount = amount,
                    assetId = assetId,
                    blinding = blinding
                )
            )
        }

        fun publicBatchDisclosurePlaintext(
            outputIndex: Int,
            commitment: BigInteger,
            policy: TransferDisclosurePolicy,
            amount: BigInteger,
            assetId: BigInteger,
            blinding: BigInteger
        ): ByteArray =
            FixedPayloadV1.encodeDisclosurePlaintextV1(
                DisclosurePlaintextV1(
                    plane = DisclosurePlaintextPlane.USER,
                    outputIndex = outputIndex,
                    policy = policy.wireValue.toLong(),
                    disclosedFieldBitmap = policy.wireValue.toLong(),
                    commitment = commitment,
                    amount = amount,
                    assetId = assetId,
                    senderSpendKeyX = BigInteger.ZERO,
                    senderSpendKeyY = BigInteger.ZERO,
                    senderViewKeyX = BigInteger.ZERO,
                    senderViewKeyY = BigInteger.ZERO,
                    recipientSpendKeyX = BigInteger.ZERO,
                    recipientSpendKeyY = BigInteger.ZERO,
                    recipientViewKeyX = BigInteger.ZERO,
                    recipientViewKeyY = BigInteger.ZERO,
                    disclosureBlinding = blinding
                )
            )

        fun canonicalPoint(seed: Long): ByteArray =
            GoClairveilCompat.encodePoint(GoClairveilCompat.derivePublicKey(BigInteger.valueOf(seed)))

        fun fieldBytes(value: BigInteger): ByteArray {
            val raw = value.toByteArray()
            val trimmed = raw.dropWhile { it.toInt() == 0 }.toByteArray()
            return ByteArray(Bytes32.SIZE).also {
                trimmed.copyInto(it, destinationOffset = Bytes32.SIZE - trimmed.size)
            }
        }
    }
}
