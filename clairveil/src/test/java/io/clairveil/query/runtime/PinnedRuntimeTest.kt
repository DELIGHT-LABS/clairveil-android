package io.clairveil.query.runtime

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.rest.HttpClairveilPrivacyApi
import io.clairveil.query.rest.PrivacyHttpTransport
import io.clairveil.query.rest.PrivacyRestConfig
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedRuntimeTest {
    private fun block(f: V2RuntimeFixture, height: Long, marker: Int) = JSONObject()
        .put("block_id", JSONObject().put("hash", Base64.toBase64String(ByteArray(32) { marker.toByte() })))
        .put("sdk_block", JSONObject().put("header", JSONObject().put("chain_id", f.observedChain).put("height", height.toString()))).toString()

    private fun V2RuntimeFixture.withTransport(transport: PrivacyHttpTransport) =
        HttpClairveilPrivacyApi(PrivacyRestConfig("https://query.example.invalid", chain), transport = transport)

    @Test fun pinnedReadsOverlapAndRecheckTheBlockOnlyAfterTheyComplete(): Unit = runBlocking {
        withTimeout(5_000) {
            val f = V2RuntimeFixture()
            f.recordIndex = 2
            f.blockResponse = { block(f, 20, 1) }
            val epoch = f.record().getString("epoch")
            val independent = listOf("configuration", "key_schedule", "circuit_config", "disclosure_config")
            val release = (independent + epoch).associateWith { CompletableDeferred<Unit>() }
            val entered = Channel<Pair<String, Long>>(Channel.UNLIMITED)
            val completed = mutableSetOf<String>()
            var headConfirmed = false
            val api = f.withTransport(object : PrivacyHttpTransport by f {
                override suspend fun get(url: String, timeoutMillis: Long): String =
                    f.get(url, timeoutMillis).also {
                        when (url.substringAfterLast('/')) {
                            "latest" -> headConfirmed = true
                            "20" -> assertEquals(release.keys, completed)
                            else -> error("Unexpected unpinned read: $url")
                        }
                    }

                override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String {
                    assertTrue(headConfirmed)
                    val route = url.substringAfterLast('/')
                    if (route == epoch) assertTrue("key_schedule" in completed)
                    entered.send(route to height)
                    release.getValue(route).await()
                    return f.getAtHeight(url, height, timeoutMillis).also { completed += route }
                }
            })
            val loading = async { ClairveilV2RuntimeLoader(api, f.trust).load() }
            assertEquals(independent.map { it to 20L }.toSet(), List(4) { entered.receive() }.toSet())
            release.getValue("key_schedule").complete(Unit)
            assertEquals(epoch to 20L, entered.receive())
            release.values.forEach { it.complete(Unit) }
            assertEquals(epoch, loading.await().auditKey.epoch.toString())
            assertEquals(1, f.calls.count { it.first.endsWith("/blocks/20") })
        }
    }

    @Test fun malformedPinnedScheduleCancelsSiblingReadsAndCannotPublishASnapshot(): Unit = runBlocking {
        withTimeout(5_000) {
            val f = V2RuntimeFixture()
            f.blockResponse = { block(f, 20, 1) }
            val circuitStarted = CompletableDeferred<Unit>()
            val circuitCancelled = CompletableDeferred<Unit>()
            var malformed = true
            val api = f.withTransport(object : PrivacyHttpTransport by f {
                override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String {
                    if (malformed && url.endsWith("/circuit_config")) {
                        circuitStarted.complete(Unit)
                        try { awaitCancellation() } finally { circuitCancelled.complete(Unit) }
                    }
                    if (malformed && url.endsWith("/key_schedule")) {
                        circuitStarted.await()
                        return JSONObject(f.getAtHeight(url, height, timeoutMillis)).put("state_height", "19").toString()
                    }
                    return f.getAtHeight(url, height, timeoutMillis)
                }
            })
            val loader = ClairveilV2RuntimeLoader(api, f.trust)
            val error = runCatching { loader.load() }.exceptionOrNull() as? ClairveilException
            assertEquals(ClairveilErrorCode.MALFORMED_RESPONSE, error?.code)
            assertTrue(circuitCancelled.isCompleted)
            assertFalse(f.calls.any { it.first.contains("/keys/") || it.first.endsWith("/blocks/20") })

            malformed = false
            f.calls.clear()
            assertEquals(20L, loader.load().block?.height)
            assertEquals(7, f.calls.size)
        }
    }

    @Test fun cancellingPinnedLoadReleasesItsReadsAndAllowsAFullRetry(): Unit = runBlocking {
        withTimeout(5_000) {
            val f = V2RuntimeFixture()
            f.blockResponse = { block(f, 20, 1) }
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            var hold = true
            val api = f.withTransport(object : PrivacyHttpTransport by f {
                override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String {
                    if (hold && url.endsWith("/circuit_config")) {
                        started.complete(Unit)
                        try { awaitCancellation() } finally { cancelled.complete(Unit) }
                    }
                    return f.getAtHeight(url, height, timeoutMillis)
                }
            })
            val loader = ClairveilV2RuntimeLoader(api, f.trust)
            val loading = async { loader.load() }
            started.await()
            loading.cancelAndJoin()
            assertTrue(cancelled.isCompleted)
            assertFalse(f.calls.any { it.first.endsWith("/blocks/20") })

            hold = false
            f.calls.clear()
            assertEquals(20L, loader.load().block?.height)
            assertEquals(7, f.calls.size)
        }
    }

    @Test fun fiveBoundariesCheckFiveHeadsButVerifyOneConfigurationOnlyAtTheSameBlock(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.blockResponse = { block(f, 20, 1) }
        val loader = ClairveilV2RuntimeLoader(f.api, f.trust)
        val states = List(5) { async(Dispatchers.IO) { loader.load() } }.awaitAll()
        states.forEach { assertSame(states.first(), it) }
        assertEquals(5, f.calls.count { it.first.endsWith("/latest") })
        assertEquals(1, f.calls.count { it.first.endsWith("/blocks/20") })
        assertEquals(5, f.calls.count { it.second == 20L })
        assertEquals(1, f.calls.count { it.first.endsWith("/configuration") })
        f.blockResponse = { block(f, 20, 2) }
        val fork = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.INVALID_CURSOR, fork.code)
        f.blockResponse = { block(f, 19, 1) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { loader.load() } }
        f.observedChain = "other"
        f.blockResponse = { block(f, 20, 1) }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { loader.load() } }
    }

    @Test fun aNewBlockReloadsEpochAndCircuitAndRejectsSplitBlockEvidence(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.blockResponse = { block(f, 20, 1) }
        val loader = ClairveilV2RuntimeLoader(f.api, f.trust)
        val first = loader.load()
        f.recordIndex = 1
        fun at21(text: String) = JSONObject(text).put("state_height", "21").toString()
        f.configuration = at21(f.configuration)
        f.scheduleOverride = JSONObject(at21(f.record().getJSONObject("schedule").toString())).put("halted", true).toString()
        f.keyOverride = at21(f.record().getJSONObject("response").toString())
        f.blockResponse = { block(f, 21, if (it == "latest") 2 else 3) }
        val fork = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.INVALID_CURSOR, fork.code)
        f.blockResponse = { block(f, 21, 2) }
        val rotated = loader.load()
        assertNotSame(first, rotated)
        check(first.auditKey.epoch != rotated.auditKey.epoch)
        assertTrue(rotated.schedule.halted)
        assertEquals(3, f.calls.count { it.first.endsWith("/circuit_config") })
        f.blockResponse = { error("head unavailable") }
        assertThrows(Exception::class.java) { runBlocking { loader.load() } }
    }

    @Test fun runtimeRequestsForColdUnchangedAndAdvancingHeads(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val loader = ClairveilV2RuntimeLoader(f.api, f.trust)
        listOf(20L, 20L, 21L, 22L).forEachIndexed { index, height ->
            fun atHeight(raw: String) = JSONObject(raw).put("state_height", height.toString()).toString()
            f.configuration = atHeight(f.configuration)
            f.scheduleOverride = atHeight(f.record().getJSONObject("schedule").toString())
            f.keyOverride = atHeight(f.record().getJSONObject("response").toString())
            f.blockResponse = { block(f, height, height.toInt()) }
            f.calls.clear()
            loader.load()
            assertEquals(listOf(7, 1, 7, 7)[index], f.calls.size)
            assertEquals(listOf(1, 0, 1, 1)[index], f.calls.count { it.first.endsWith("/configuration") })
        }
    }

    @Test fun aMissingHeadCanRecoverButCannotDowngradeAnEstablishedAnchor(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val loader = ClairveilV2RuntimeLoader(f.api, f.trust)
        assertEquals(null, loader.load().block)
        assertEquals(null, loader.load().block) // Legacy providers can keep serving full, uncached verification.
        assertEquals(2, f.calls.count { it.first.endsWith("/blocks/latest") })
        assertEquals(2, f.calls.count { it.first.endsWith("/node_info") })

        f.blockResponse = { block(f, 20, 1) }
        val anchored = loader.load()
        assertEquals(20L, anchored.block?.height)
        f.blockResponse = null
        f.calls.clear()
        val unavailable = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.QUERY_UNAVAILABLE, unavailable.code)
        assertEquals(listOf("latest"), f.calls.map { it.first.substringAfterLast('/') })

        f.blockResponse = { block(f, 20, 1) }
        assertSame(anchored, loader.load())
        assertEquals(listOf("latest", "latest"), f.calls.map { it.first.substringAfterLast('/') })
    }

    @Test fun legacyHttpConfigReadsDoNotRequireHistoricalSupportButAuditReadsDo(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val api = f.withTransport(object : PrivacyHttpTransport by f {
            override suspend fun getAtHeight(url: String, height: Long, timeoutMillis: Long): String {
                if (url.endsWith("/circuit_config") || url.endsWith("/disclosure_config")) {
                    throw ClairveilException(ClairveilErrorCode.UNSUPPORTED_OPERATION, "This gateway serves V1 config only at latest")
                }
                return f.getAtHeight(url, height, timeoutMillis)
            }
        })
        val loader = ClairveilV2RuntimeLoader(api, f.trust)
        assertEquals(null, loader.load().block)
        assertEquals(
            listOf("latest", "node_info", "configuration", "key_schedule", f.record().getString("epoch"), "circuit_config", "disclosure_config"),
            f.calls.map { it.first.substringAfterLast('/') }
        )
        assertEquals(listOf(null, null, null, 20L, 20L, null, null), f.calls.map { it.second })

        f.calls.clear()
        f.scheduleOverride = JSONObject(f.record().getJSONObject("schedule").toString()).put("state_height", "19").toString()
        val wrongHeight = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.MALFORMED_RESPONSE, wrongHeight.code)
        assertEquals(listOf("latest", "node_info", "configuration", "key_schedule"), f.calls.map { it.first.substringAfterLast('/') })

        f.calls.clear()
        f.scheduleOverride = null
        f.blockResponse = { block(f, 20, 1) }
        val unsupported = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.UNSUPPORTED_OPERATION, unsupported.code)
        assertEquals(listOf("latest"), f.calls.filter { it.second == null }.map { it.first.substringAfterLast('/') })
    }

    @Test fun aMissingHistoricalBlockDoesNotPublishOrDowngradeAPinnedSnapshot(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.blockResponse = { id -> if (id == "latest") block(f, 20, 1) else throw io.clairveil.query.rest.PrivacyHttpException(404) }
        val loader = ClairveilV2RuntimeLoader(f.api, f.trust)
        val missing = assertThrows(ClairveilException::class.java) { runBlocking { loader.load() } }
        assertEquals(ClairveilErrorCode.QUERY_UNAVAILABLE, missing.code)
        assertEquals(listOf("latest", "20"), f.calls.filter { it.second == null }.map { it.first.substringAfterLast('/') })

        f.calls.clear()
        f.blockResponse = { block(f, 20, 1) }
        assertEquals(20L, loader.load().block?.height)
        assertEquals(7, f.calls.size)
    }

    @Test fun noBlockCapabilityNeverHitsAnEarlierRuntime(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val loader = ClairveilV2RuntimeLoader(object : ClairveilPrivacyReadApi by f.api {}, f.trust)
        repeat(5) { loader.load() }
        assertEquals(30, f.calls.size)
        f.calls.chunked(6).forEach { load ->
            assertEquals(
                listOf("node_info", "configuration", "key_schedule", f.record().getString("epoch"), "circuit_config", "disclosure_config"),
                load.map { it.first.substringAfterLast('/') }
            )
            assertEquals(listOf(null, null, 20L, 20L, null, null), load.map { it.second })
        }
        f.configuration = JSONObject(f.configuration).put("network_nonce", "AA==").toString()
        assertThrows(Exception::class.java) { runBlocking { loader.load() } }
    }
}
