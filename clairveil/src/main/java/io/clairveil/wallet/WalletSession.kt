package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.operation.v2.ClairveilV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.storage.PrivacyNoteScope

/** Shared by the account and its short-lived helper receiver, including their reservation index. */
internal class WalletSession(
    trust: V2RuntimeTrust,
    val api: ClairveilPrivacyReadApi,
    val material: PrivacyMaterial,
    storage: ClairveilStorage,
    val proving: ClairveilProving,
    val decodeAddress: (String) -> ByteArray,
    val fundingPrincipal: suspend () -> ByteArray,
    submitter: (AuditProofSnapshotSource) -> ClairveilV2Submitter,
    nowUnix: () -> Long
) {
    private val runtime = ClairveilV2RuntimeLoader(api, trust)
    val snapshots = walletSnapshots(runtime, proving.artifacts)
    val scope = PrivacyNoteScope.auditV2(trust.chainId, "privacy", material.shieldedAddress.encoded, trust.networkNonce)
    val reservations = storage.manager(scope)
    private val reader = ClairveilV2Reader(trust, api, storage.notes, proving.cryptography, runtime, reservations)
    val reads = AccountWalletReads(reader, material)
    val notes = WalletNoteInventory(reader, api, material, storage.notes, reservations, scope)
    val proofs = WalletProofPreparer(material, api, storage, proving, snapshots, reservations, submitter(snapshots), nowUnix)

    init { require(proving.artifacts.identity == trust.circuitIdentity) { "Local artifacts differ from trusted network" } }

    suspend fun verifyHelperCheckpoint(snapshot: V2RuntimeSnapshot) = reader.verifyHelperCheckpoint(material, snapshot)
}

private fun walletSnapshots(runtime: ClairveilV2RuntimeLoader, artifacts: AuditVerifierArtifacts): AuditProofSnapshotSource =
    AuditProofSnapshotSource {
        val state = runtime.load()
        require(!state.schedule.halted) { "V2 runtime is halted" }
        artifacts.snapshot(state)
    }
