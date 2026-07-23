package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ClairveilPublicModelContractTest {
    @Test
    fun exposesLatestProtocolVersions() {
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
    }
}
