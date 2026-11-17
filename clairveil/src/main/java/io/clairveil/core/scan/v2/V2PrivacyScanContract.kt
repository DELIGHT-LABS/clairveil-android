package io.clairveil.core.scan.v2

import io.clairveil.core.audit.v2.AuditContextV2
import io.clairveil.core.audit.v2.AuditKeyV2
import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.encoding.v2.V2Encoding
import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.scan.PrivacyScanOutputV2
import io.clairveil.core.scan.PrivacyScanSummaryV2
import io.clairveil.core.transaction.v2.V2OutputEffect
import io.clairveil.core.types.Bytes32

internal object V2PrivacyScanContract {
    fun kind(eventType: String): AuditKind = when (eventType) {
        "deposit" -> AuditKind.DEPOSIT
        "shielded_transfer" -> AuditKind.TRANSFER
        "batch_transfer" -> AuditKind.BATCH_TRANSFER
        "withdraw" -> AuditKind.WITHDRAW
        else -> error("Unknown V2 event type")
    }

    fun validate(summary: PrivacyScanSummaryV2) = checked {
        require(summary.globalSequence > 0 && summary.effectId.size == 32)
        require(summary.circuitSetId == AuditContextV2.CIRCUIT_SET_ID && summary.payloadVersion == "privacy-fixed-v2")
        require(summary.txHash.isEmpty() || summary.txHash.size == 32)
        require(summary.auditEpoch.signum() > 0)
        require(summary.auditKeyId.matches(Regex("[0-9a-f]{64}")))
        AuditKeyV2.parse(summary.auditTargetPubKey, Bytes32.fromHex(summary.auditKeyId))
        require(summary.nullifiers.distinct().size == summary.nullifiers.size)
        summary.nullifiers.forEach { V2Encoding.field(it.toByteArray(), true) }
        when (kind(summary.eventType)) {
            AuditKind.DEPOSIT -> require(summary.outputCount == 1 && summary.nullifiers.isEmpty())
            AuditKind.TRANSFER -> require(summary.outputCount == 2 && summary.nullifiers.size == 2)
            AuditKind.BATCH_TRANSFER -> require(summary.outputCount in 1..32 && summary.nullifiers.size in 1..16)
            AuditKind.WITHDRAW -> require(summary.outputCount == 0 && summary.nullifiers.size == 1)
        }
    }

    fun validate(output: PrivacyScanOutputV2, summary: PrivacyScanSummaryV2) = checked {
        require(output.height == summary.height && output.globalSequence == summary.globalSequence && output.eventType == summary.eventType)
        require(output.outputIndex in 0 until summary.outputCount)
        require(output.txHash.contentEquals(summary.txHash) && output.effectId.contentEquals(summary.effectId))
        require(output.circuitSetId == summary.circuitSetId && output.payloadVersion == summary.payloadVersion && output.scanSchemaVersion == summary.scanSchemaVersion)
        require(output.auditKeyId == summary.auditKeyId && output.auditEpoch == summary.auditEpoch && output.auditTargetPubKey.contentEquals(summary.auditTargetPubKey))
        require(output.leafIndexFound && output.leafIndex != null && output.leafIndex >= 0)
        require(output.auditDisclosurePayload.isEmpty()) { "V2 has no per-output audit ECIES payload" }
        val kind = kind(summary.eventType)
        val sentinel = kind == AuditKind.DEPOSIT || kind == AuditKind.TRANSFER && output.outputIndex == 1
        val mode = if (sentinel) {
            require(output.userDisclosureMode.isEmpty())
            UserDisclosureMode.NONE
        } else {
            when (output.userDisclosureMode) {
                "USER_DISCLOSURE_MODE_NONE" -> UserDisclosureMode.NONE
                "USER_DISCLOSURE_MODE_PUBLIC" -> UserDisclosureMode.PUBLIC
                "USER_DISCLOSURE_MODE_RECIPIENT_ENCRYPTED" -> UserDisclosureMode.RECIPIENT_ENCRYPTED
                else -> error("Invalid V2 disclosure mode")
            }
        }
        require(if (kind == AuditKind.DEPOSIT) output.ciphertext.isEmpty() else output.encryptedNote.isEmpty())
        V2OutputEffect(
            requireNotNull(output.commitment), if (kind == AuditKind.DEPOSIT) output.encryptedNote else output.ciphertext,
            output.viewTag, output.userPrivacyPolicy, mode,
            output.userDisclosureDigest.takeIf { it.isNotEmpty() }?.let(Bytes32::from), output.userDisclosureTargetPubKey,
            output.userDisclosurePayload, output.fullDisclosureDigest.takeIf { it.isNotEmpty() }?.let(Bytes32::from), output.selfViewDisclosurePayload
        ).validate(kind, output.outputIndex)
    }

    private inline fun checked(block: () -> Unit) {
        try { block() } catch (error: Exception) {
            throw ClairveilException(ClairveilErrorCode.MALFORMED_RESPONSE, "Invalid audit V2 privacy scan record", error)
        }
    }
}
