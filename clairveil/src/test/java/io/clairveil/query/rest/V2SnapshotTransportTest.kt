package io.clairveil.query.rest

import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger

class V2SnapshotTransportTest {
    @Test
    fun realGetAndPostTransportSendSnapshotHeightHeadersToExactRoutes(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        MockWebServer().use { server ->
            val api = HttpClairveilPrivacyApi(PrivacyRestConfig(server.url("/").toString(), f.chain))
            server.enqueue(MockResponse().setBody(f.configuration))
            api.getAuditConfigurationV2()
            assertNull(server.takeRequest().getHeader("x-cosmos-block-height"))
            server.enqueue(atHeight(20).setBody(f.record().getJSONObject("schedule").toString()))
            api.getAuditKeyScheduleV2(20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v2/audit/key_schedule", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody(f.record().getJSONObject("response").toString()))
            api.getAuditKeyV2(BigInteger.ONE, 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v2/audit/keys/1", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody(f.page(0).toString()))
            api.getPrivacyScanAtHeight(PrivacyScanCursorV1(f.chain), 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v1/privacy_scan", it.path); assertEquals("POST", it.method); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
            server.enqueue(atHeight(20).setBody("{\"statuses\":[]}"))
            api.checkNullifiersAtHeight(listOf(io.clairveil.core.types.Bytes32.from(ByteArray(32) { 1 })), 20)
            server.takeRequest().let { assertEquals("/clairveil/privacy/v1/nullifiers", it.path); assertEquals("20", it.getHeader("x-cosmos-block-height")) }
        }
    }

    @Test
    fun rootMetadataHeightAndQueryBlockHeightRemainIndependent(): Unit = runBlocking {
        MockWebServer().use { server ->
            val api = HttpClairveilPrivacyApi(PrivacyRestConfig(server.url("/").toString(), "fixture-chain-1"))
            val root = io.clairveil.core.types.Bytes32.from(ByteArray(31) + byteArrayOf(9))
            val commitment = io.clairveil.core.types.Bytes32.from(ByteArray(31) + byteArrayOf(7))
            server.enqueue(atHeight(20).setBody("""{"root_hex":"${root.toHex()}","snapshot_height":"11","leaf_count":"1","paths":[]}"""))
            val result = api.getCommitmentPathsAtRoot(listOf(commitment), root, stateHeight = 20)
            assertEquals(11, result.snapshotHeight.toInt())
            val request = server.takeRequest()
            assertEquals("20", request.getHeader("x-cosmos-block-height"))
            assertEquals("/clairveil/privacy/v1/commitment_paths_at_root", request.path)
            assertEquals(0, JSONObject(request.body.readUtf8()).getLong("snapshot_height").toInt())
        }
    }

    private fun atHeight(height: Int) = MockResponse().setHeader("x-cosmos-block-height", height)

    @Test fun extraNullifierRowsCannotEstablishUnspentEvidence() {
        val requested = io.clairveil.core.types.Bytes32.from(ByteArray(32) { 1 })
        val raw = """{"statuses":[{"nullifier":"${requested.toHex()}","used":false},{"nullifier":"${"ff".repeat(32)}","used":false}]}"""
        assertThrows(Exception::class.java) { HttpV2NullifierDecoder.decode(raw, listOf(requested)) }
    }

    @Test fun unacknowledgedOrConflictingHeightsAndRedirectsFailClosed() {
        MockWebServer().use { server ->
            val url = server.url("/pinned").toString()
            val transport = JavaNetPrivacyHttpTransport()
            for (response in listOf(MockResponse(), atHeight(4), atHeight(5).setHeader("grpc-metadata-x-cosmos-block-height", 4), atHeight(4).addHeader("x-cosmos-block-height", 5))) {
                server.enqueue(response.setBody("{}"))
                assertThrows(Exception::class.java) { runBlocking { transport.postJsonAtHeight(url, "{}", 5, 2000) } }
            }
            server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", server.url("/unsigned")))
            assertThrows(PrivacyHttpException::class.java) { runBlocking { transport.postJson(url, "{}", 2000) } }
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun decoderPreservesUnsignedEpochAndRejectsTruncationMalformedFlagsAndLegacyEnvelopes(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val cursor = PrivacyScanCursorV1(f.chain)
        val page = f.page(0)
        for (key in listOf("summaries", "outputs")) page.getJSONArray(key).getJSONObject(0).put("audit_key_epoch", "18446744073709551615")
        f.scanOverride = page.toString()
        assertEquals(BigInteger("18446744073709551615"), f.api.getPrivacyScanAtHeight(cursor, 20).summaries.single().auditEpoch)
        for (key in listOf("output_index", "leaf_index", "user_privacy_policy")) {
            val invalid = f.page(0)
            invalid.getJSONArray("outputs").getJSONObject(0).put(key, "18446744073709551615")
            f.scanOverride = invalid.toString()
            assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        }
        for (key in listOf("has_more", "outputs", "scan_schema_version")) {
            f.scanOverride = f.page(0).put(key, 1).toString()
            assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        }
        val invalid = f.page(0)
        invalid.getJSONArray("outputs").getJSONObject(0).put("encrypted_note", "AA==")
        f.scanOverride = invalid.toString()
        assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
        f.scanOverride = f.page(0).put("next_cursor", JSONObject().put("height", "-1")).toString()
        assertThrows(Exception::class.java) { runBlocking { f.api.getPrivacyScanAtHeight(cursor, 20) } }
    }
}
