package io.clairveil.core.disclosure.v2

import io.clairveil.core.crypto.GoClairveilCompat
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.proof.v2.AuditVectorRoots
import io.clairveil.core.protocol.ClairveilProtocol
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

/** Hash domains retained by the current V2 batch circuit, not a legacy transaction codec. */
internal object BatchDisclosureHash {
    private const val USER_DISCLOSURE_DOMAIN = "clairveil.user-disclosure.v2"
    private const val USER_DISCLOSURE_LEAF_DOMAIN = "clairveil.user-disclosure-leaf.v1"
    private const val FULL_DISCLOSURE_DOMAIN = "clairveil.full-disclosure.v2"

    fun userDisclosureVectorRoot(
        count: Int,
        policies: List<Int>,
        rawDigests: List<BigInteger>
    ): BigInteger {
        val capacity = ClairveilProtocol.BATCH_TRANSFER_MAX_OUTPUTS
        clairveilRequire(count in 1..capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "user disclosure vector count must be in 1..$capacity"
        }
        clairveilRequire(policies.size == capacity && rawDigests.size == capacity, ClairveilErrorCode.INVALID_PAYLOAD) {
            "user disclosure vector requires exactly $capacity policies and raw digests"
        }
        val leafDomain = GoClairveilCompat.domainFieldV1(USER_DISCLOSURE_LEAF_DOMAIN)
        val values = policies.indices.map { index ->
            val policy = policies[index]
            val raw = rawDigests[index]
            requireFieldElement("user disclosure raw digest $index", raw)
            clairveilRequire(policy in 0..TransferDisclosurePolicy.AMOUNT_FROM_TO.wireValue, ClairveilErrorCode.INVALID_PAYLOAD) {
                "user disclosure policy $policy at output $index exceeds 3-bit policy"
            }
            if (index >= count) {
                clairveilRequire(policy == 0 && raw.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "disabled user disclosure output $index must use zero policy and raw digest"
                }
                BigInteger.ZERO
            } else {
                clairveilRequire(policy != 0 || raw.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "all-private output $index must use zero raw user disclosure digest"
                }
                clairveilRequire(policy == 0 || raw.signum() != 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                    "disclosed output $index must use a non-zero raw user disclosure digest"
                }
                GoClairveilCompat.mimcHash(
                    leafDomain,
                    BigInteger.valueOf(index.toLong()),
                    BigInteger.ONE,
                    BigInteger.valueOf(policy.toLong()),
                    raw
                )
            }
        }
        return V2Encoding.field(AuditVectorRoots.root("user_disclosure", values.take(count).map { Bytes32.from(V2Encoding.field(it)) }, 32).toByteArray())
    }

    fun userDisclosureDigest(
        outputIndex: Int,
        commitment: BigInteger,
        policy: TransferDisclosurePolicy,
        selectedAmount: BigInteger,
        selectedFromSpendX: BigInteger,
        selectedFromSpendY: BigInteger,
        selectedFromViewX: BigInteger,
        selectedFromViewY: BigInteger,
        selectedToSpendX: BigInteger,
        selectedToSpendY: BigInteger,
        selectedToViewX: BigInteger,
        selectedToViewY: BigInteger,
        assetId: BigInteger,
        blinding: BigInteger
    ): BigInteger {
        if (policy == TransferDisclosurePolicy.ALL_PRIVATE) {
            clairveilRequire(blinding.signum() == 0, ClairveilErrorCode.INVALID_PAYLOAD) {
                "all-private disclosure must use zero blinding"
            }
            return BigInteger.ZERO
        }
        requireFieldElement("commitment", commitment)
        requireNonZeroField("user disclosure blinding", blinding)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.domainFieldV1(USER_DISCLOSURE_DOMAIN),
            BigInteger.valueOf(outputIndex.toLong()),
            commitment,
            BigInteger.valueOf(policy.wireValue.toLong()),
            BigInteger.valueOf(policy.wireValue.toLong()),
            selectedAmount,
            selectedFromSpendX,
            selectedFromSpendY,
            selectedFromViewX,
            selectedFromViewY,
            selectedToSpendX,
            selectedToSpendY,
            selectedToViewX,
            selectedToViewY,
            assetId,
            blinding
        )
    }

    fun fullDisclosureDigest(
        outputIndex: Int,
        commitment: BigInteger,
        amount: BigInteger,
        assetId: BigInteger,
        senderSpendKeyX: BigInteger,
        senderSpendKeyY: BigInteger,
        senderViewKeyX: BigInteger,
        senderViewKeyY: BigInteger,
        recipientSpendKeyX: BigInteger,
        recipientSpendKeyY: BigInteger,
        recipientViewKeyX: BigInteger,
        recipientViewKeyY: BigInteger,
        blinding: BigInteger
    ): BigInteger {
        listOf(
            "commitment" to commitment,
            "amount" to amount,
            "asset id" to assetId,
            "sender spend key x" to senderSpendKeyX,
            "sender spend key y" to senderSpendKeyY,
            "sender view key x" to senderViewKeyX,
            "sender view key y" to senderViewKeyY,
            "recipient spend key x" to recipientSpendKeyX,
            "recipient spend key y" to recipientSpendKeyY,
            "recipient view key x" to recipientViewKeyX,
            "recipient view key y" to recipientViewKeyY
        ).forEach { (name, value) -> requireFieldElement(name, value) }
        requireNonZeroField("full disclosure blinding", blinding)
        return GoClairveilCompat.mimcHash(
            GoClairveilCompat.domainFieldV1(FULL_DISCLOSURE_DOMAIN),
            BigInteger.valueOf(outputIndex.toLong()),
            commitment,
            amount,
            assetId,
            senderSpendKeyX,
            senderSpendKeyY,
            senderViewKeyX,
            senderViewKeyY,
            recipientSpendKeyX,
            recipientSpendKeyY,
            recipientViewKeyX,
            recipientViewKeyY,
            blinding
        )
    }

    private fun requireNonZeroField(name: String, value: BigInteger) {
        requireFieldElement(name, value)
        clairveilRequire(value.signum() > 0, ClairveilErrorCode.INVALID_PAYLOAD) {
            "$name must be non-zero"
        }
    }

    private fun requireFieldElement(name: String, value: BigInteger) {
        clairveilRequire(value.signum() >= 0 && value < GoClairveilCompat.fieldModulus, ClairveilErrorCode.INVALID_PAYLOAD) {
            "$name must be a canonical BN254 field element"
        }
    }
}
