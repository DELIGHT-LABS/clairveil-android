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
        assertEquals(1, ClairveilProtocol.VIEW_TAG_VERSION)
        assertEquals(2, ClairveilProtocol.VIEW_TAG_LENGTH)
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
    }
}
