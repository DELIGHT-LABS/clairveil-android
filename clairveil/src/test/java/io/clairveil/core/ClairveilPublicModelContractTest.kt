package io.clairveil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ClairveilPublicModelContractTest {
    @Test
    fun exposesLatestProtocolVersions() {
        assertEquals("v3", ClairveilProtocol.TRANSFER_PAYLOAD_VERSION)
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
    }
}
