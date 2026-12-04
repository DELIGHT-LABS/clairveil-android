package io.clairveil.query.runtime

import io.clairveil.core.encoding.Hex
import io.clairveil.core.runtime.AuditCircuitIdentity
import io.clairveil.core.runtime.AuditEpochKeyV2
import io.clairveil.core.types.Bytes32
import io.clairveil.support.V2RuntimeFixture
import kotlinx.coroutines.runBlocking
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class ClairveilV2RuntimeTest {
    @Test
    fun pendingEpochAndActivationMustBeAConsistentFuturePair(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val valid = JSONObject(f.record().getJSONObject("schedule").toString()).put("next_epoch", "2").put("next_activation_height", "21")
        f.scheduleOverride = valid.toString()
        assertEquals(BigInteger.valueOf(2), ClairveilV2RuntimeLoader(f.api, f.trust).load().schedule.nextEpoch)
        for ((key, value) in listOf("next_epoch" to "0", "next_epoch" to "1", "next_activation_height" to "0", "next_activation_height" to "20")) {
            f.scheduleOverride = JSONObject(valid.toString()).put(key, value).toString()
            assertThrows(Exception::class.java) { runBlocking { ClairveilV2RuntimeLoader(f.api, f.trust).load() } }
        }
    }

    @Test
    fun officialGoProtobufIdentityKeyRecordAndPoPMatchAcrossFullUint64EpochRange(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        assertEquals("fad307abddd0daa1c880f2e423668f5c58a0e578", f.json.getString("commit"))
        assertEquals(f.json.getString("identity_hex"), Hex.encode(AuditCircuitIdentity.encode(f.identity)))
        for (i in 0..2) {
            f.recordIndex = i
            val snapshot = ClairveilV2RuntimeLoader(f.api, f.trust).load()
            assertEquals(BigInteger(f.record().getString("epoch")), snapshot.auditKey.epoch)
            assertEquals(f.json.getString("network_digest"), snapshot.networkDigest.toHex())
            assertEquals(20L, snapshot.stateHeight)
            assertFalse(snapshot.schedule.halted)
            val queries = f.calls.filter { it.first.contains("/key_schedule") || it.first.contains("/keys/") }
            assertTrue(queries.all { it.second == 20L })
        }
    }

    @Test
    fun alteredKeyRecordFieldsAndPossessionProofCannotProduceATrustedSnapshot(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        val original = Base64.decode(f.record().getJSONObject("response").getString("record"))
        val network = Bytes32.fromHex(f.json.getString("network_digest"))
        for (offset in listOf(0, 9, 10, 43, 44, 115, 123, 124, 163, 164, 230, 260)) {
            val corrupted = original.copyOf().also { it[offset] = (it[offset].toInt() xor 1).toByte() }
            assertThrows("offset $offset", Exception::class.java) { AuditEpochKeyV2.parse(corrupted, network, 1) }
        }
        assertThrows(Exception::class.java) { AuditEpochKeyV2.parse(original + 0, network, 1) }
        assertThrows(Exception::class.java) { AuditEpochKeyV2.parse(original, Bytes32.from(ByteArray(32)), 1) }
    }

    @Test
    fun wrongChainGenesisCircuitIdentityStoreKeyOrSnapshotHeightFailsClosed(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        suspend fun reject() { assertThrows(Exception::class.java) { runBlocking { ClairveilV2RuntimeLoader(f.api, f.trust).load() } } }
        f.observedChain = "different"; reject()
        assertEquals(listOf("latest", "node_info"), f.calls.map { it.first.substringAfterLast('/') })
        f.observedChain = f.chain
        for (key in listOf("network_nonce", "circuit_identity", "initial_height")) {
            val config = JSONObject(f.json.getJSONObject("configuration").toString())
            config.put(key, if (key == "initial_height") "2" else Base64.toBase64String(ByteArray(32)))
            f.configuration = config.toString(); reject()
        }
        f.configuration = f.json.getJSONObject("configuration").toString()
        for (key in listOf("store_key", "state_height")) {
            val response = JSONObject(f.record().getJSONObject("response").toString())
            response.put(key, if (key == "state_height") "19" else Base64.toBase64String(ByteArray(9)))
            f.keyOverride = response.toString(); reject()
        }
    }

    @Test
    fun haltedOrMissingLocalManifestIsReportedWithoutDisablingReadOnlyRecovery(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        f.manifestAvailable = false
        assertFalse(ClairveilV2RuntimeLoader(f.api, f.trust).load().manifestAvailable)
        f.manifestAvailable = true
        f.scheduleOverride = JSONObject(f.record().getJSONObject("schedule").toString()).put("halted", true).toString()
        assertTrue(ClairveilV2RuntimeLoader(f.api, f.trust).load().schedule.halted)
    }

    @Test
    fun malformedNumbersAndNoncanonicalBase64AreRejectedAtTheHttpBoundary(): Unit = runBlocking {
        val f = V2RuntimeFixture()
        for (value in listOf("01", "-1", "18446744073709551616", "1.0", true)) {
            f.scheduleOverride = JSONObject(f.record().getJSONObject("schedule").toString()).put("active_epoch", value).toString()
            assertThrows(Exception::class.java) { runBlocking { f.api.getAuditKeyScheduleV2(20) } }
        }
        f.configuration = JSONObject(f.configuration).put("network_nonce", " " + f.json.getJSONObject("configuration").getString("network_nonce")).toString()
        assertThrows(Exception::class.java) { runBlocking { f.api.getAuditConfigurationV2() } }
    }
}
