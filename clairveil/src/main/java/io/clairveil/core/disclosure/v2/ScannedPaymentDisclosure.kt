package io.clairveil.core.disclosure.v2

import io.clairveil.core.account.PrivacyMaterial
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.TransferDisclosurePolicy
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.types.Bytes32

/** Declaration from an SDK-validated scan output. Holds public evidence only, never wallet keys or decrypted fields. */
public class ScannedPaymentDisclosure private constructor(
    public val mode: UserDisclosureMode,
    public val policy: TransferDisclosurePolicy,
    output: PrivacyScanOutputV2
) {
    private val commitment = output.commitment
    private val index = output.outputIndex.toLong()
    private val kind = if (output.eventType == "batch_transfer") AuditKind.BATCH_TRANSFER else AuditKind.TRANSFER
    private val target = output.userDisclosureTargetPubKey.takeIf { it.size == 32 }?.let(Bytes32::from)
    private val digest = output.userDisclosureDigest.takeIf { it.size == 32 }?.let(Bytes32::from)
    private val encrypted = if (mode == UserDisclosureMode.RECIPIENT_ENCRYPTED) output.userDisclosurePayload.copyOf() else byteArrayOf()

    /** True only for authenticated encrypted data for this account, commitment, output index, kind and policy. */
    public fun opensFor(material: PrivacyMaterial): Boolean {
        if (mode != UserDisclosureMode.RECIPIENT_ENCRYPTED || commitment == null || target == null || digest == null) return false
        material.requireOpen()
        val key = when (target) {
            material.encryptionPublicKey -> material.viewKey
            material.disclosurePublicKey?.compressed -> material.disclosureKey
            else -> return false
        }
        return try {
            V2DisclosureService.decodeUser(encrypted, mode, digest, commitment, index, key, kind).policy == policy.wireValue.toLong()
        } catch (_: Exception) { false }
    }

    public companion object {
        public fun isPaymentOutput(output: PrivacyScanOutputV2): Boolean =
            output.eventType == "shielded_transfer" && output.outputIndex == 0 || output.eventType == "batch_transfer" && output.outputIndex in 0..31

        public fun from(output: PrivacyScanOutputV2): ScannedPaymentDisclosure? {
            if (!isPaymentOutput(output)) return null
            val mode = scanDisclosureMode(output.userDisclosureMode) ?: return null
            if (output.userPrivacyPolicy !in 0..7 || (mode == UserDisclosureMode.NONE) != (output.userPrivacyPolicy == 0)) return null
            return ScannedPaymentDisclosure(mode, TransferDisclosurePolicy.fromWireValue(output.userPrivacyPolicy), output)
        }
    }
}

internal fun scanDisclosureMode(value: String): UserDisclosureMode? = when (value) {
    "USER_DISCLOSURE_MODE_NONE" -> UserDisclosureMode.NONE
    "USER_DISCLOSURE_MODE_PUBLIC" -> UserDisclosureMode.PUBLIC
    "USER_DISCLOSURE_MODE_RECIPIENT_ENCRYPTED" -> UserDisclosureMode.RECIPIENT_ENCRYPTED
    else -> null
}
