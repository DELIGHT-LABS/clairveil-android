package io.clairveil.sample.wallet

import io.clairveil.core.audit.v2.AuditKind
import io.clairveil.core.crypto.SecretBytes32
import io.clairveil.core.disclosure.UserDisclosureMode
import io.clairveil.core.disclosure.v2.V2DisclosureService
import io.clairveil.core.encoding.Hex
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.scan.PrivacyScanCursorV1
import io.clairveil.core.scan.PrivacyScanPageAccumulator
import io.clairveil.core.scan.PrivacyScanValidationStateV2
import io.clairveil.core.scan.asValidatedAfter
import io.clairveil.core.types.Bytes32

internal object DisclosureInspector {
    suspend fun inspect(session: SampleSession, hash: String, privateKey: SecretBytes32?, selfView: Boolean): String {
        val normalized = hash.removePrefix("0x").uppercase()
        require(normalized.matches(Regex("[0-9A-F]{64}"))) { "Expected a Cosmos transaction hash" }
        val tx = session.receipt(normalized)
        require(tx.code == 0) { "Transaction did not execute successfully" }
        val height = requireNotNull(tx.height)
        val runtime = session.wallet.runtime()
        require(height in session.profile.trust.initialHeight..runtime.stateHeight) { "Receipt is outside the trusted history" }
        var cursor = PrivacyScanCursorV1(session.profile.config.chainId, height = height - 1, outputLimit = 32, eventLimit = 20)
        val accumulator = PrivacyScanPageAccumulator()
        val validation = PrivacyScanValidationStateV2()
        val result = mutableListOf<String>()
        for (pageNumber in 0 until 100) {
            val page = session.client.queries.getPrivacyScanAtHeight(cursor, runtime.stateHeight).asValidatedAfter(cursor, validation, ClairveilNoteFormat.AUDIT_V2)
            for (event in accumulator.acceptV2(page)) {
                if (event.summary.height != height || Hex.encode(event.summary.txHash).uppercase() != normalized) continue
                val kind = when (event.summary.eventType) { "shielded_transfer" -> AuditKind.TRANSFER; "batch_transfer" -> AuditKind.BATCH_TRANSFER; else -> continue }
                for (output in event.outputs) {
                    val payload = if (selfView) output.selfViewDisclosurePayload else output.userDisclosurePayload
                    if (payload.isEmpty()) continue
                    val mode = when (output.userDisclosureMode) { "USER_DISCLOSURE_MODE_PUBLIC" -> UserDisclosureMode.PUBLIC; "USER_DISCLOSURE_MODE_RECIPIENT_ENCRYPTED" -> UserDisclosureMode.RECIPIENT_ENCRYPTED; else -> UserDisclosureMode.NONE }
                    val plain = if (selfView) {
                        V2DisclosureService.decodeSelfView(payload, Bytes32.from(output.fullDisclosureDigest), requireNotNull(output.commitment), output.outputIndex.toLong(), requireNotNull(privateKey) { "Self-view requires a disclosure key" }, kind)
                    } else {
                        V2DisclosureService.decodeUser(payload, mode, Bytes32.from(output.userDisclosureDigest), requireNotNull(output.commitment), output.outputIndex.toLong(), privateKey, kind)
                    }
                    result += buildString {
                        appendLine("Output ${output.outputIndex} / ${plain.plane}")
                        appendLine("Commitment: ${plain.commitment.toHex()}")
                        appendLine("Policy: ${plain.policy}")
                        if (plain.bitmap and 1L != 0L) appendLine("Amount (base): ${plain.amount}")
                        plain.senderSpend?.let { appendLine("Sender spend key: ${it.compressed.toHex()}") }
                        plain.recipientSpend?.let { appendLine("Recipient spend key: ${it.compressed.toHex()}") }
                        append("Digest and commitment verified")
                    }
                }
            }
            if (!page.hasMore || page.nextCursor.height > height) return result.joinToString("\n\n").ifEmpty { "No matching disclosure payload" }
            cursor = page.nextCursor
        }
        error("Disclosure search reached its page limit before completing the block")
    }
}
