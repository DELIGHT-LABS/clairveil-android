package io.clairveil.e2e

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.amount.BaseUnits
import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureService
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.types.Bytes32
import io.clairveil.cosmos.query.ClairveilCosmosApi
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.storage.ClairveilNoteStoreScanCommit
import io.clairveil.storage.InMemoryClairveilNoteStore
import io.clairveil.storage.NoteSpendState
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNoteRecordCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal object CosmosV2LiveScanChecks {
    suspend fun verifyDisclosures(env: CosmosV2LiveEnvironment, api: ClairveilCosmosApi, alice: PrivacyMaterial, bob: PrivacyMaterial, commitments: List<Bytes32>) {
        val runtime = ClairveilV2RuntimeLoader(api, env.trust).load()
        var cursor = PrivacyScanCursorV1(env.config.chainId, outputLimit = 1, eventLimit = 1)
        val outputs = mutableListOf<PrivacyScanOutputV2>()
        var complete = false
        for (i in 0 until 10000) {
            val page = api.getPrivacyScanAtHeight(cursor, runtime.stateHeight)
            outputs += page.outputs.filter { it.commitment in commitments }
            cursor = page.nextCursor
            if (!page.hasMore) { complete = true; break }
        }
        check(complete)
        assertEquals(commitments.size, outputs.size)
        val byCommitment = outputs.associateBy { it.commitment }
        for (i in commitments.indices) {
            val output = requireNotNull(byCommitment[commitments[i]])
            val full = V2DisclosureService.decodeSelfView(
                output.selfViewDisclosurePayload,
                Bytes32.from(output.fullDisclosureDigest),
                commitments[i],
                i.toLong(),
                alice.disclosureKey,
                AuditKind.BATCH_TRANSFER
            )
            assertEquals(listOf(7L, 8L, 75L)[i].toBigInteger(), full.amount.toBaseUnits().value)
            if (i < 2) {
                val user = V2DisclosureService.decodeUser(
                    output.userDisclosurePayload,
                    if (i == 0) UserDisclosureMode.PUBLIC else UserDisclosureMode.RECIPIENT_ENCRYPTED,
                    Bytes32.from(output.userDisclosureDigest),
                    commitments[i],
                    i.toLong(),
                    bob.disclosureKey,
                    AuditKind.BATCH_TRANSFER
                )
                assertEquals(full.amount, user.amount)
                assertEquals(bob.shieldedAddress.spendPublicKey, user.recipientSpend)
            }
        }
    }

    suspend fun verifySplitRestartAndRowReload(env: CosmosV2LiveEnvironment, api: ClairveilCosmosApi, material: PrivacyMaterial, expected: Long) {
        val runtime = ClairveilV2RuntimeLoader(api, env.trust)
        val notes = InMemoryClairveilNoteStore()
        var complete = false
        var partial = false
        for (i in 0 until 10000) {
            // Recreate the runtime on every single-output page; only the store carries continuation state.
            val reader = ClairveilV2Reader(env.trust, api, notes, env.proving.cryptography, runtime)
            val progress = reader.synchronize(material, maxPages = 1, outputLimit = 1, eventLimit = 1)
            partial = partial || requireNotNull(notes.readPrivacyScanCheckpoint(env.config.chainId).validation).pendingSummaries.isNotEmpty()
            if (!progress.hasMore) { complete = true; break }
        }
        assertTrue(complete && partial)
        val scope = PrivacyNoteScope.auditV2(env.config.chainId, "privacy", material.shieldedAddress.encoded, env.trust.networkNonce)
        val records = notes.listTracked().map { StoredNoteRecordCodec.decode(StoredNoteRecordCodec.encode(it, scope), scope) }
        assertTrue(records.any { it.state == NoteSpendState.SPENT })
        assertFalse(records.any { it.state == NoteSpendState.VERIFIED_UNSPENT })
        val version = notes.readScanVersion(env.config.chainId)
        val checkpoint = version.checkpoint
        val reopened = InMemoryClairveilNoteStore()
        reopened.bindScope(scope)
        reopened.commitScanAt(
            ClairveilNoteStoreScanCommit(env.config.chainId, records, privacyScanCursor = checkpoint.cursor, privacyScanValidationState = checkpoint.validation, scope = scope),
            reopened.readScanVersion(env.config.chainId).revision,
            version.observedHeight,
            requireNotNull(version.block)
        )
        val reader = ClairveilV2Reader(env.trust, api, reopened, env.proving.cryptography, runtime)
        val asset = AssetId("uclair")
        val inventory = reader.inventory(material, asset)
        assertEquals(BaseUnits.of(expected), inventory.available.fold(BaseUnits.ZERO) { sum, note -> sum + note.note.amount })
        assertEquals(checkpoint.cursor, reopened.readPrivacyScanCheckpoint(env.config.chainId).cursor)
        assertFalse(reader.synchronize(material, maxPages = 1).hasMore)
        assertEquals(records.size, reopened.listTracked().size)
    }
}
