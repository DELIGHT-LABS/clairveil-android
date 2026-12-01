package io.clairveil.sample.wallet

import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.proof.v2.AuditFieldCircuit
import io.clairveil.core.query.CircuitIdentity
import io.clairveil.core.query.CircuitSetIdentity
import io.clairveil.core.runtime.V2RuntimeTrust
import io.clairveil.core.types.Bytes32
import io.clairveil.cosmos.account.ClairveilCosmosAccounts
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.prover.v2.AuditVerifierArtifacts
import io.clairveil.sample.data.SampleCrypto
import org.bouncycastle.util.encoders.Base64
import org.json.JSONObject
import java.net.URI

internal class SampleProfile private constructor(val json: JSONObject, val config: ClairveilCosmosConfig, val trust: V2RuntimeTrust, val artifacts: AuditVerifierArtifacts, val prover: String, val symbol: String, val id: String) {
    val isMarooLocal = json.optString("transport") == "maroo-local-evm"
    val feeLabel get() = if (isMarooLocal) "Maximum EVM fee" else "Fee"
    init {
        if (isMarooLocal) {
            require(config.chainId == "maroo-1" && config.denom == "aokrw" && config.accountPrefix == "maroo" && config.shieldedAddressPrefix == "clairs")
            require(config.restEndpoint == "http://127.0.0.1:1317" && prover == "http://127.0.0.1:28080")
        }
    }
    suspend fun accounts(): List<DevelopmentAccount> {
        val accounts = mutableListOf<DevelopmentAccount>()
        try {
            val rows = json.getJSONArray("accounts")
            require(rows.length() in 2..8)
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.getString("id").also { require(it.isNotBlank()) }
                val label = row.getString("label")
                val signer = DevelopmentSigner(SecretBytes32.fromHex(row.getString("private_key_hex")))
                try {
                    val address = if (isMarooLocal) signer.evmAddress() else signer.address(config.accountPrefix)
                    require(address == row.getString("address")) { "Development account address mismatch" }
                    val material = if (isMarooLocal) {
                        signer.marooMaterial()
                    } else {
                        val pub = signer.publicKey()
                        val signature = signer.signRootMessage(ClairveilCosmosAccounts.rootSigningMessageForPublicKey(pub, config.accountPrefix))
                        try { ClairveilCosmosAccounts.deriveFromRootSignature(pub, signature, config.accountPrefix, config.shieldedAddressPrefix, config.chainId) } finally { signature.fill(0) }
                    }
                    accounts += DevelopmentAccount(id, label, address, signer, material)
                } catch (error: Throwable) { signer.close(); throw error }
            }
            require(accounts.size in 2..8 && accounts.map { it.id }.distinct().size == accounts.size && accounts.map { it.address }.distinct().size == accounts.size)
            return accounts
        } catch (error: Throwable) { accounts.forEach { it.close() }; throw error }
    }
    override fun toString(): String = "SampleProfile(<redacted>)"
    companion object {
        fun withEndpoints(original: JSONObject, rest: String, prover: String): ByteArray {
            val updated = JSONObject(original.toString())
            val endpoints = updated.getJSONObject("endpoints")
            val target = origin(prover.trim())
            if (target != origin(endpoints.getString("prover"))) updated.remove("prover_token")
            endpoints.put("rest", origin(rest.trim())).put("prover", target)
            return updated.toString().encodeToByteArray()
        }

        fun parse(raw: ByteArray): SampleProfile {
            require(raw.size in 1..2097152) { "Profile exceeds size limit" }
            val json = JSONObject(raw.toString(Charsets.UTF_8))
            require(json.getString("schema_version") == "clairveil.sample.local.v1" && json.opt("development_only") == true) { "Only explicit development profiles are supported" }
            val chain = json.getJSONObject("chain")
            val endpoints = json.getJSONObject("endpoints")
            val config = ClairveilCosmosConfig(origin(endpoints.getString("rest")), chain.getString("id"), chain.getString("prefix"), chain.getString("shielded_prefix"), chain.getString("denom"), chain.getInt("display_exponent"), chain.getString("fee_amount"), chain.getLong("gas_limit"))
            require(config.displayExponent in 0..18 && config.feeAmount.matches(Regex("[0-9]+" + Regex.escape(config.denom))))
            val manifest = Base64.decode(json.getString("manifest_base64"))
            val identity = JSONObject(manifest.toString(Charsets.UTF_8)).getJSONObject("circuit_set_identity").let { id ->
                val circuits = id.getJSONArray("circuits")
                CircuitSetIdentity(
                    id.getString("schema_version"),
                    id.getString("circuit_set_id"),
                    id.getString("curve"),
                    List(circuits.length()) { index ->
                        val c = circuits.getJSONObject(index)
                        CircuitIdentity(c.getString("circuit_id"), c.getString("verifying_key_sha256"), c.getString("public_input_schema_sha256"))
                    }
                )
            }
            val nonce = Bytes32.from(Base64.decode(chain.getString("network_nonce_base64")))
            val trust = V2RuntimeTrust(config.chainId, nonce, chain.getLong("initial_height"), identity)
            val keys = json.getJSONObject("verifying_keys")
            val artifacts = AuditVerifierArtifacts.load(manifest, identity, AuditFieldCircuit.entries.associateWith { Base64.decode(keys.getString(it.circuitId)) }, allowDevelopmentArtifacts = true)
            val fingerprint = Hex.encode(SampleCrypto.sha256("${config.chainId}\n${nonce.toHex()}\n${artifacts.manifestHash.toHex()}".encodeToByteArray()))
            return SampleProfile(json, config, trust, artifacts, origin(endpoints.getString("prover")), chain.getString("symbol"), fingerprint)
        }
        private fun origin(value: String): String = URI(value.trimEnd('/')).let {
            require(it.host != null && it.rawUserInfo == null && it.rawQuery == null && it.rawFragment == null && it.rawPath.isNullOrEmpty()) { "Endpoint must be an origin" }
            require(it.scheme == "https" || it.scheme == "http" && it.host in setOf("127.0.0.1", "localhost")) { "HTTP is restricted to local development" }
            it.toString()
        }
    }
}
