package io.clairveil.storage

import io.clairveil.core.account.ShieldedAddressCodec
import io.clairveil.core.asset.AssetId
import io.clairveil.core.encoding.Bech32
import io.clairveil.core.encoding.Hex
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.note.ClairveilNote
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.note.NoteSource
import io.clairveil.core.note.v2.V2NoteCodec
import io.clairveil.core.types.Bytes32
import org.json.JSONObject

/** Versioned, plaintext database row. The host must encrypt it at rest and transact it with its checkpoint. */
public object StoredNoteRecordCodec {
    public const val VERSION: Int = 3
    private const val MAX_RECORD_SIZE = 16384
    private val rowKeys = setOf("version", "payload_version", "scope", "note_hex", "asset_id", "commitment", "nullifier", "state", "source", "spent_height")
    private val scopeKeys = setOf("chain_id", "pool", "shielded_address", "network_digest")

    public fun encode(record: StoredNote, scope: PrivacyNoteScope): String = encode(record, scope, null)

    @JvmSynthetic
    internal fun encode(record: StoredNote, scope: PrivacyNoteScope, onEncoded: ((String) -> Unit)?): String {
        validate(record, scope)
        val bytes = V2NoteCodec.encode(record.note)
        val plaintext = try { Hex.encode(bytes) } finally { bytes.fill(0) }
        return JSONObject().put("version", VERSION).put("payload_version", scope.format.payloadVersion)
            .put("scope", scopeJson(scope)).put("note_hex", plaintext)
            .put("asset_id", record.note.assetId.value).put("commitment", record.commitment.toHex())
            .put("nullifier", record.nullifier?.toHex() ?: JSONObject.NULL).put("state", record.state.name)
            .put(
                "source",
                record.source?.let {
                    JSONObject().put("height", it.height?.toString() ?: JSONObject.NULL)
                        .put("tx_hash", it.txHash ?: JSONObject.NULL)
                } ?: JSONObject.NULL
            )
            .put("spent_height", record.spentAtHeightOrBlock?.toString() ?: JSONObject.NULL).toString()
            .also {
                require(it.length <= MAX_RECORD_SIZE) { "Note row exceeds size limit" }
                onEncoded?.invoke(plaintext)
            }
    }

    /** Cached VERIFIED_UNSPENT and Merkle paths never confer spending authority after reload. */
    public fun decode(encoded: String, expectedScope: PrivacyNoteScope): StoredNote = decode(encoded, expectedScope, ::decodeOrigin)

    internal fun decodeOrigin(plaintext: String, scope: PrivacyNoteScope): ClairveilNote {
        val bytes = hex(plaintext)
        return try {
            V2NoteCodec.decode(bytes, shieldedPrefix = Bech32.decode(scope.shieldedAddress).first).also {
                require(it.recipient.encoded == scope.shieldedAddress.lowercase()) { "Note belongs to another wallet" }
            }
        } finally { bytes.fill(0) }
    }

    @JvmSynthetic
    internal fun decode(encoded: String, expectedScope: PrivacyNoteScope, origin: (String, PrivacyNoteScope) -> ClairveilNote): StoredNote {
        requireV2(expectedScope)
        try {
            require(encoded.length <= MAX_RECORD_SIZE) { "Note row exceeds size limit" }
            val json = JSONObject(encoded)
            if (json.opt("version") !is Number || json.get("version").toString() != VERSION.toString() ||
                json.opt("payload_version") != ClairveilNoteFormat.AUDIT_V2.payloadVersion
            ) {
                throw ClairveilException(ClairveilErrorCode.STORAGE_MIGRATION_REQUIRED, "A V2 partition requires storage row version 3; migrate or rescan explicitly")
            }
            require(keys(json) == rowKeys) { "Unknown or missing note row fields" }
            val scope = json.getJSONObject("scope")
            val expected = scopeJson(expectedScope)
            if (keys(scope) != scopeKeys || scopeKeys.any { scope.opt(it) != expected.get(it) }) {
                throw ClairveilException(ClairveilErrorCode.STORAGE_SCOPE_MISMATCH, "Note row belongs to another wallet, network, pool or format")
            }
            val assetId = AssetId(string(json, "asset_id"))
            val decoded = origin(string(json, "note_hex"), expectedScope)
            val source = if (json.isNull("source")) {
                null
            } else {
                json.getJSONObject("source").let {
                    require(keys(it) == setOf("height", "tx_hash"))
                    NoteSource(height(it, "height"), if (it.isNull("tx_hash")) null else string(it, "tx_hash"))
                }
            }
            val persistedState = NoteSpendState.valueOf(string(json, "state"))
            return StoredNote(
                expectedScope.chainId, Bytes32.from(hex(string(json, "commitment"))),
                decoded.withMetadata(assetId, source),
                if (persistedState == NoteSpendState.VERIFIED_UNSPENT) NoteSpendState.UNVERIFIED else persistedState,
                null, if (json.isNull("nullifier")) null else Bytes32.from(hex(string(json, "nullifier"))),
                source, height(json, "spent_height"), ClairveilNoteFormat.AUDIT_V2
            ).also { validate(it, expectedScope) }
        } catch (error: ClairveilException) {
            throw error
        } catch (error: Exception) {
            throw ClairveilException(ClairveilErrorCode.SCHEMA_VALIDATION_FAILED, "Invalid V2 stored note row", error)
        }
    }

    public fun validate(record: StoredNote, scope: PrivacyNoteScope) {
        requireV2(scope)
        require(record.format == scope.format && record.chainId == scope.chainId) { "Note partition mismatch" }
        val identity = record.note.verifiedIdentity()
        if (record.note.recipient.encoded != scope.shieldedAddress) {
            val owner = ShieldedAddressCodec.decode(scope.shieldedAddress)
            require(owner.spendPublicKey == record.note.recipient.spendPublicKey && owner.viewPublicKey == record.note.recipient.viewPublicKey) { "Note belongs to another wallet" }
        }
        require(identity.commitment == record.commitment) { "Stored commitment mismatch" }
        require(record.nullifier == null || record.nullifier == identity.nullifier) { "Stored nullifier mismatch" }
        require(record.source?.height == null || record.source.height >= 0)
        require(record.spentAtHeightOrBlock == null || record.spentAtHeightOrBlock >= 0)
    }

    private fun requireV2(scope: PrivacyNoteScope) {
        require(scope.format == ClairveilNoteFormat.AUDIT_V2 && scope.networkDigest != null) { "This codec requires an explicit V2 scope" }
    }
    private fun scopeJson(scope: PrivacyNoteScope): JSONObject = JSONObject().put("chain_id", scope.chainId).put("pool", scope.pool)
        .put("shielded_address", scope.shieldedAddress).put("network_digest", requireNotNull(scope.networkDigest).toHex())
    private fun string(json: JSONObject, key: String): String = (json.get(key) as? String) ?: error("String required: " + key)
    private fun keys(json: JSONObject): Set<String> = json.keys().asSequence().toSet()
    private fun hex(value: String): ByteArray = Hex.decode(value).also { require(Hex.encode(it) == value) { "Noncanonical hex" } }
    private fun height(json: JSONObject, key: String): Long? = if (json.isNull(key)) {
        null
    } else {
        string(json, key).let {
            require(it == "0" || it.matches(Regex("[1-9][0-9]*"))) { "Noncanonical height" }
            it.toLong().also { value -> require(value >= 0) }
        }
    }
}
