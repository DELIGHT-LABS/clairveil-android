package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.asset.AssetId
import io.clairveil.core.note.v2.V2NoteRecoveryProvider
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.operation.PrivacyScanProgress
import io.clairveil.query.ClairveilPrivacyReadApi
import io.clairveil.query.rest.HttpClairveilPrivacyApi
import io.clairveil.query.rest.PrivacyRestConfig
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.storage.ClairveilNoteStore
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.storage.StoredNote

/** An account-bound read API. No chain signing, witness upload or broadcast. Note recovery still needs private material. */
public interface ClairveilWalletReader {
    /** Discover and check at most maxPages of scan results. available is null until a total can be reported safely. */
    public suspend fun refreshBalance(asset: AssetId, maxPages: Int = 20): PrivacyBalanceSnapshot

    /** For progress or all-asset discovery; publishes complete events and saves partial ones atomically. */
    public suspend fun synchronize(maxPages: Int = 1000): PrivacyScanProgress

    /** Recheck known notes, optionally across all assets, without advancing the cursor. Not a list of spend authority. */
    public suspend fun knownNotes(asset: AssetId? = null): List<StoredNote>

    /** Check the deployment and inspect its configuration without a note scan or a prover. */
    public suspend fun runtime(): V2RuntimeSnapshot

    public companion object {
        public fun open(
            restEndpoint: String,
            network: V2RuntimeTrust,
            material: PrivacyMaterial,
            notes: ClairveilNoteStore,
            recovery: V2NoteRecoveryProvider,
            reservationIndex: ClairveilReservationIndex? = null
        ): ClairveilWalletReader = open(
            HttpClairveilPrivacyApi(PrivacyRestConfig(restEndpoint, network.chainId)),
            network,
            material,
            notes,
            recovery,
            reservationIndex
        )

        /** For a host-provided query adapter. It must honor the same authenticated network and pinned-height contract. */
        public fun open(
            queries: ClairveilPrivacyReadApi,
            network: V2RuntimeTrust,
            material: PrivacyMaterial,
            notes: ClairveilNoteStore,
            recovery: V2NoteRecoveryProvider,
            reservationIndex: ClairveilReservationIndex? = null
        ): ClairveilWalletReader {
            val scope = PrivacyNoteScope.auditV2(network.chainId, "privacy", material.shieldedAddress.encoded, network.networkNonce)
            val reader = ClairveilV2Reader(network, queries, notes, recovery, ClairveilV2RuntimeLoader(queries, network), reservationIndex?.manager(scope))
            return AccountWalletReads(reader, material)
        }
    }
}
