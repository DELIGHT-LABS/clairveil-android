package io.clairveil.cosmos.transaction.v2

import io.clairveil.core.asset.AssetId
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.encoding.Bech32
import io.clairveil.cosmos.config.ClairveilCosmosConfig
import io.clairveil.cosmos.transaction.CosmosClairveilMsg
import io.clairveil.prover.v2.VerifiedAuditProof

/** No amount, recipient or output overrides: each is derived from the verified proof. */
public class CosmosV2MessageBuilder(private val config: ClairveilCosmosConfig) {
    init {
        require(config.accountPrefix == config.accountPrefix.lowercase())
        require(config.denom.matches(Regex("[A-Za-z][A-Za-z0-9/:._-]{2,127}"))) { "Invalid canonical Cosmos denom" }
    }

    public fun build(verified: VerifiedAuditProof, creator: String): CosmosClairveilMsg.AuditV2 {
        require(verified.snapshot.runtime.trust.chainId == config.chainId) { "V2 proof belongs to another chain" }
        val creatorBytes = canonicalAddress(creator)
        val intent = verified.intent
        val transparent = intent.kind == AuditKind.DEPOSIT || intent.kind == AuditKind.WITHDRAW
        val amount = if (transparent) {
            val asset = AssetId(config.denom).toFieldBytes()
            require(intent.publicAsset == asset) { "Proof-bound asset does not match the Cosmos denom" }
            requireNotNull(intent.publicAmount).toBaseUnits().value.toString() + config.denom
        } else {
            null
        }
        val recipient = when (intent.kind) {
            AuditKind.DEPOSIT -> {
                require(intent.principal.contentEquals(creatorBytes)) { "Deposit creator must be the proof-bound principal, not a relayer" }
                null
            }
            AuditKind.WITHDRAW -> Bech32.encode(config.accountPrefix, intent.principal).also(::canonicalAddress)
            else -> null
        }
        verified.audit.validate(verified.publicInputs.context)
        return CosmosClairveilMsg.AuditV2(creator, amount, recipient, verified)
    }

    internal fun canonicalAddress(address: String): ByteArray {
        val (prefix, raw) = Bech32.decode(address)
        require(prefix == config.accountPrefix && raw.size in 1..255 && Bech32.encode(prefix, raw) == address) {
            "Expected a canonical ${config.accountPrefix} account address"
        }
        return raw
    }
}
