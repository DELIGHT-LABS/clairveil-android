package io.clairveil.sample.preflight

import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteCipher
import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.prover.v2.HttpAuditFieldProver
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.sample.wallet.SampleProfile
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.wallet.ClairveilWalletReader
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI

/** Read-only check with the exact profile the device will receive; never sends a witness or transaction. */
class SampleLocalProfileTest {
    @Test fun disposableAccountsTrustPinsAndLiveProverAgree(): Unit = runBlocking {
        val file = File(requireNotNull(System.getProperty("clairveil.sampleProfile")))
        require(file.length() in 1..2097152)
        val raw = file.readBytes()
        val profile = try { SampleProfile.parse(raw) } finally { raw.fill(0) }
        require(profile.config.chainId.startsWith("android-v2-e2e-"))
        require(listOf(profile.prover, profile.config.restEndpoint).all { URI(it).host == "127.0.0.1" })
        val accounts = profile.accounts()
        try {
            assertEquals(setOf("alice", "bob", "relayer"), accounts.map { it.id }.toSet())
            val home = ClairveilWalletReader.open(
                restEndpoint = profile.config.restEndpoint,
                network = profile.trust,
                material = accounts.first().material,
                notes = InMemoryClairveilNoteStore(),
                recovery = V2NoteCipher()
            )
            val balance = home.refreshBalance(AssetId(profile.config.denom), maxPages = 100)
            assertTrue(balance.isFullyVerified)
            assertNull(balance.available) // No reservation index on this independent reader.
            val api = ClairveilCosmosClient(profile.config, accounts.first().signer).queries
            val snapshot = ClairveilV2RuntimeLoader(api, profile.trust).load()
            assertTrue(!snapshot.schedule.halted && snapshot.stateHeight >= profile.trust.initialHeight)
            assertEquals(snapshot.networkDigest, profile.artifacts.snapshot(snapshot).runtime.networkDigest)
            for (account in accounts) assertEquals(account.address, api.getAccountInfo(account.address).address)
            val ready = HttpAuditFieldProver(profile.prover).readiness()
            assertTrue(ready.isReady && ready.supportsAuditField)
        } finally { accounts.forEach { it.close() } }
    }
}
