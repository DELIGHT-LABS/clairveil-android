package io.clairveil.wallet

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.asset.AssetId
import io.clairveil.core.runtime.V2RuntimeSnapshot
import io.clairveil.operation.ClairveilV2Reader
import io.clairveil.operation.PrivacyBalanceSnapshot
import io.clairveil.operation.PrivacyNoteInventory
import io.clairveil.operation.PrivacyScanProgress
import io.clairveil.storage.StoredNote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Both entry points use the same account binding and threading for all reads. */
internal class AccountWalletReads(private val reader: ClairveilV2Reader, private val material: PrivacyMaterial) : ClairveilWalletReader {
    override suspend fun runtime(): V2RuntimeSnapshot = withContext(Dispatchers.IO) { reader.getRuntime() }
    override suspend fun refreshBalance(asset: AssetId, maxPages: Int): PrivacyBalanceSnapshot = withContext(Dispatchers.IO) { reader.refreshBalance(material, asset, maxPages) }
    override suspend fun synchronize(maxPages: Int): PrivacyScanProgress = withContext(Dispatchers.IO) { reader.synchronize(material, maxPages) }
    override suspend fun knownNotes(asset: AssetId?): List<StoredNote> = inventory(asset).tracked
    suspend fun inventory(asset: AssetId?): PrivacyNoteInventory = withContext(Dispatchers.IO) { reader.inventory(material, asset) }
}
