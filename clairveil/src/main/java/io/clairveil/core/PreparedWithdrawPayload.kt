package io.clairveil.core

import org.json.JSONObject
import java.math.BigInteger

public data class PreparedWithdrawPayload(
    public val proofHex: String,
    public val rootHex: String,
    public val nullifierHex: String,
    public val amount: String,
    public val recipient: String,
    public val chainId: String,
    public val version: String = ClairveilProtocol.WITHDRAW_PAYLOAD_VERSION,
    public val expiresAtUnix: Long,
    public val payloadHash: String = computePayloadHash(
        proofHex = proofHex,
        rootHex = rootHex,
        nullifierHex = nullifierHex,
        amount = amount,
        recipient = recipient,
        chainId = chainId,
        version = version,
        expiresAtUnix = expiresAtUnix
    )
) {
    init {
        clairveilRequire(proofHex.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw proof_hex must not be blank"
        }
        val decodedProof = proofBytes()
        clairveilRequire(decodedProof.isNotEmpty(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw proof_hex must decode to proof bytes"
        }
        requireCanonicalHex("proof_hex", proofHex, decodedProof)
        requireCanonicalHex("root_hex", rootHex, root().toByteArray())
        requireCanonicalHex("nullifier_hex", nullifierHex, nullifier().toByteArray())
        val decodedPayloadHash = Hex.decode(payloadHash)
        clairveilRequire(decodedPayloadHash.size == Bytes32.SIZE, ClairveilErrorCode.INVALID_HEX) {
            "Prepared withdraw payload_hash must be ${Bytes32.SIZE} bytes"
        }
        requireCanonicalHex("payload_hash", payloadHash, decodedPayloadHash)
        parseAmount()
        requireCanonicalRecipient()
        clairveilRequire(chainId.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw chain_id must not be blank"
        }
        clairveilRequire(expiresAtUnix > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw expires_at_unix must be positive"
        }
    }

    public fun proofBytes(): ByteArray = Hex.decode(proofHex)

    public fun root(): Bytes32 = Bytes32.fromHex(rootHex)

    public fun nullifier(): Bytes32 = Bytes32.fromHex(nullifierHex)

    public fun amountBaseUnits(): BaseUnits = BaseUnits(parseAmount().first)

    public fun denom(): String = parseAmount().second

    public fun recipientPrefix(): String = Bech32.decode(recipient).first

    public fun recipientBytes(): ByteArray {
        val bytes = Bech32.decode(recipient).second
        clairveilRequire(bytes.size == 20, ClairveilErrorCode.INVALID_ADDRESS) {
            "Prepared withdraw recipient must decode to a 20-byte account address, got ${bytes.size}"
        }
        return bytes
    }

    public fun validate(
        nowUnix: Long = System.currentTimeMillis() / 1_000L,
        expectedChainId: String? = null,
        expectedDenom: String? = null,
        expectedRecipientPrefix: String? = null
    ): PreparedWithdrawPayload {
        clairveilRequire(version == ClairveilProtocol.WITHDRAW_PAYLOAD_VERSION, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Unsupported prepared withdraw payload version $version"
        }
        expectedChainId?.let { expected ->
            clairveilRequire(chainId == expected, ClairveilErrorCode.INVALID_PAYLOAD) {
                "Prepared withdraw chain_id mismatch: expected $expected, got $chainId"
            }
        }
        expectedDenom?.let { expected ->
            clairveilRequire(denom() == expected, ClairveilErrorCode.INVALID_AMOUNT) {
                "Prepared withdraw denom mismatch: expected $expected, got ${denom()}"
            }
        }
        expectedRecipientPrefix?.trim()?.takeIf { it.isNotEmpty() }?.let { expected ->
            val normalizedExpected = expected.lowercase()
            clairveilRequire(recipientPrefix() == normalizedExpected, ClairveilErrorCode.INVALID_ADDRESS) {
                "Prepared withdraw recipient prefix mismatch: expected $normalizedExpected, got ${recipientPrefix()}"
            }
        }
        clairveilRequire(nowUnix <= expiresAtUnix, ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw payload expired"
        }
        clairveilRequire(payloadHash == expectedPayloadHash(), ClairveilErrorCode.INVALID_PAYLOAD) {
            "Prepared withdraw payload_hash mismatch"
        }
        return this
    }

    public fun expectedPayloadHash(): String = computePayloadHash(
        proofHex = proofHex,
        rootHex = rootHex,
        nullifierHex = nullifierHex,
        amount = amount,
        recipient = recipient,
        chainId = chainId,
        version = version,
        expiresAtUnix = expiresAtUnix
    )

    public fun toJson(indentSpaces: Int? = null): String {
        val json = JSONObject()
            .put("proof_hex", proofHex)
            .put("root_hex", rootHex)
            .put("nullifier_hex", nullifierHex)
            .put("amount", amount)
            .put("recipient", recipient)
            .put("chain_id", chainId)
            .put("version", version)
            .put("expires_at_unix", expiresAtUnix)
            .put("payload_hash", payloadHash)
        return indentSpaces?.let(json::toString) ?: json.toString()
    }

    private fun parseAmount(): Pair<BigInteger, String> = parseCanonicalCoin(amount)

    private fun requireCanonicalRecipient() {
        val prefix = recipientPrefix()
        val bytes = recipientBytes()
        clairveilRequire(recipient == Bech32.encode(prefix, bytes), ClairveilErrorCode.INVALID_ADDRESS) {
            "Prepared withdraw recipient must be lowercase canonical Bech32"
        }
    }

    public companion object {
        public fun fromWithdrawPayload(
            payload: WithdrawPayload,
            proofBytes: ByteArray
        ): PreparedWithdrawPayload = PreparedWithdrawPayload(
            proofHex = Hex.encode(proofBytes),
            rootHex = payload.root.toHex(),
            nullifierHex = payload.input.nullifier.toHex(),
            amount = "${payload.input.amount.value}${payload.assetDenom}",
            recipient = payload.transparentRecipient,
            chainId = payload.chainId,
            version = payload.version,
            expiresAtUnix = payload.expiresAtUnix
        )

        public fun fromJson(json: String): PreparedWithdrawPayload {
            val obj = JSONObject(json)
            return PreparedWithdrawPayload(
                proofHex = requiredString(obj, "proof_hex"),
                rootHex = requiredString(obj, "root_hex"),
                nullifierHex = requiredString(obj, "nullifier_hex"),
                amount = requiredString(obj, "amount"),
                recipient = requiredString(obj, "recipient"),
                chainId = requiredString(obj, "chain_id"),
                version = requiredString(obj, "version"),
                expiresAtUnix = obj.optLong("expires_at_unix", 0L),
                payloadHash = requiredString(obj, "payload_hash")
            )
        }

        public fun computePayloadHash(
            proofHex: String,
            rootHex: String,
            nullifierHex: String,
            amount: String,
            recipient: String,
            chainId: String,
            version: String,
            expiresAtUnix: Long
        ): String {
            val source = listOf(
                version,
                proofHex,
                rootHex,
                nullifierHex,
                amount,
                recipient,
                chainId,
                expiresAtUnix.toString()
            ).joinToString(separator = "\n")
            return Hex.encode(CryptoPrimitives.sha256(source.encodeToByteArray()))
        }

        private fun requireCanonicalHex(
            fieldName: String,
            value: String,
            decoded: ByteArray
        ) {
            clairveilRequire(value == Hex.encode(decoded), ClairveilErrorCode.INVALID_HEX) {
                "Prepared withdraw $fieldName must be lowercase canonical hex without 0x prefix"
            }
        }

        private fun requiredString(obj: JSONObject, key: String): String {
            val value = obj.optString(key, "")
            clairveilRequire(value.isNotBlank(), ClairveilErrorCode.INVALID_PAYLOAD) {
                "Prepared withdraw payload missing $key"
            }
            return value
        }

        private fun parseCanonicalCoin(value: String): Pair<BigInteger, String> {
            val trimmed = value.trim()
            clairveilRequire(value == trimmed, ClairveilErrorCode.INVALID_AMOUNT) {
                "Prepared withdraw amount must not contain surrounding whitespace"
            }
            val split = trimmed.indexOfFirst { !it.isDigit() }
            clairveilRequire(split > 0 && split < trimmed.length, ClairveilErrorCode.INVALID_AMOUNT) {
                "Prepared withdraw amount must be a canonical coin string"
            }
            val amount = try {
                BigInteger(trimmed.substring(0, split))
            } catch (error: NumberFormatException) {
                clairveilError(ClairveilErrorCode.INVALID_AMOUNT, "Invalid prepared withdraw amount", error)
            }
            clairveilRequire(amount > BigInteger.ZERO, ClairveilErrorCode.INVALID_AMOUNT) {
                "Prepared withdraw amount must be positive"
            }
            val denom = trimmed.substring(split)
            clairveilRequire(denom.isNotBlank(), ClairveilErrorCode.INVALID_AMOUNT) {
                "Prepared withdraw denom must not be blank"
            }
            return amount to denom
        }
    }
}
