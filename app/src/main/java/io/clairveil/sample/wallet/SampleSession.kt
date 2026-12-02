package io.clairveil.sample.wallet

import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Hex
import io.clairveil.cosmos.ClairveilCosmosClient
import io.clairveil.cosmos.transaction.v2.CosmosV2Submitter
import io.clairveil.prover.v2.AuditProofSnapshotSource
import io.clairveil.prover.v2.HttpAuditFieldProver
import io.clairveil.query.rest.JavaNetPrivacyHttpTransport
import io.clairveil.query.runtime.ClairveilV2RuntimeLoader
import io.clairveil.sample.data.SampleCrypto
import io.clairveil.sample.data.SampleDatabase
import io.clairveil.sample.data.SampleJournal
import io.clairveil.sample.data.SqliteNoteStore
import io.clairveil.sample.data.SqliteReservationStore
import io.clairveil.sample.maroo.MarooDeployments
import io.clairveil.sample.maroo.MarooLocalWallet
import io.clairveil.storage.PrivacyNoteScope
import io.clairveil.wallet.ClairveilProving
import io.clairveil.wallet.ClairveilReservationIndex
import io.clairveil.wallet.ClairveilStorage
import io.clairveil.wallet.ClairveilWallet
import io.clairveil.wallet.JvmClairveilCryptography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.math.BigInteger

internal class SampleSession private constructor(val profile: SampleProfile, val accounts: List<DevelopmentAccount>, val account: DevelopmentAccount, val notes: SqliteNoteStore, val reservations: SqliteReservationStore, val journal: SampleJournal, val storage: ClairveilStorage, val prover: HttpAuditFieldProver, val proving: ClairveilProving, val client: ClairveilCosmosClient, val wallet: ClairveilWallet, val maroo: MarooLocalWallet?) : AutoCloseable {
    val asset = AssetId(profile.config.denom)
    suspend fun bank(address: String): BigInteger {
        maroo?.let { return it.rpc.getBalanceWei(address) }
        val denom = profile.config.denom
        val coin = get("/cosmos/bank/v1beta1/balances/$address/by_denom?denom=${java.net.URLEncoder.encode(denom, "UTF-8")}").getJSONObject("balance")
        require(coin.getString("denom") == denom) { "Bank returned a different asset" }
        return coin.getString("amount").toBigInteger().also { require(it.signum() >= 0) }
    }
    suspend fun receipt(hash: String) = maroo?.receipt(hash) ?: client.queries.getCommittedTx(hash)
    suspend fun get(path: String): JSONObject = withContext(Dispatchers.IO) { JSONObject(JavaNetPrivacyHttpTransport().get(profile.config.restEndpoint + path, 30000)) }
    fun relaySubmitter(relayer: DevelopmentAccount): io.clairveil.operation.v2.ClairveilV2Submitter {
        require(relayer.id != account.id) { "Choose a different relayer account" }
        val client = ClairveilCosmosClient(profile.config, relayer.signer)
        val runtime = ClairveilV2RuntimeLoader(client.queries, profile.trust)
        val snapshots = AuditProofSnapshotSource { profile.artifacts.snapshot(runtime.load()) }
        return maroo?.relay(relayer, snapshots) ?: CosmosV2Submitter(profile.config, client.queries, relayer.signer, snapshots)
    }
    override fun close() { storage.close(); accounts.forEach { it.close() } }
    companion object {
        suspend fun create(profile: SampleProfile, accountId: String?, db: SampleDatabase, indexKey: ByteArray): SampleSession {
            if (profile.isMarooLocal) MarooDeployments.requireAdapter()
            val accounts = profile.accounts()
            var candidate: ClairveilStorage? = null
            try {
                val account = accounts.firstOrNull { it.id == accountId } ?: accounts.first()
                val scope = PrivacyNoteScope.auditV2(profile.config.chainId, "privacy", account.material.shieldedAddress.encoded, profile.trust.networkNonce)
                val partition = profile.id + ":" + Hex.encode(SampleCrypto.sha256(account.material.shieldedAddress.encoded.encodeToByteArray()))
                val notes = SqliteNoteStore(db, "notes:$partition", scope)
                val reservations = SqliteReservationStore(db, "reservations:$partition")
                val journal = SampleJournal(db, "journal:${profile.id}", profile.isMarooLocal)
                val storage = ClairveilStorage(notes, ClairveilReservationIndex(reservations, indexKey)) { journal.open(it, account.id) }
                candidate = storage
                val prover = HttpAuditFieldProver(profile.prover, authTokenProvider = { profile.json.optString("prover_token").takeIf { it.isNotBlank() } }, timeoutMillis = 600000)
                val proving = ClairveilProving(prover, profile.artifacts, JvmClairveilCryptography.forDevelopmentOnly())
                val client = ClairveilCosmosClient(profile.config, account.signer)
                val maroo = if (profile.isMarooLocal) MarooLocalWallet(profile, client.queries) else null
                val wallet = maroo?.client(account)?.wallet(profile.trust, account.material, storage, proving) ?: client.wallet(profile.trust, account.material, storage, proving)
                notes.bindScope(scope)
                return SampleSession(profile, accounts, account, notes, reservations, journal, storage, prover, proving, client, wallet, maroo)
            } catch (error: Throwable) { candidate?.close(); accounts.forEach { it.close() }; throw error }
        }
    }
}
