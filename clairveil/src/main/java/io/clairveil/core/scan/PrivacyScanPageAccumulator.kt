package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.ClairveilException
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.scan.v2.V2PrivacyScanContract

public class PrivacyScanPageAccumulator {
    private val summariesByEvent = LinkedHashMap<PrivacyScanEventKey, PrivacyScanSummaryV2>()
    private val outputsByEvent = LinkedHashMap<PrivacyScanEventKey, LinkedHashMap<Int, PrivacyScanOutputV2>>()

    internal fun snapshot(validation: PrivacyScanValidationStateV2): PrivacyScanValidationStateSnapshotV2 =
        validation.snapshot().copy(
            pendingSummaries = summariesByEvent.values.map { it.detached() },
            pendingOutputs = outputsByEvent.values.flatMap { it.values }.map { it.detached() }
        )

    internal fun restore(state: PrivacyScanValidationStateSnapshotV2) {
        state.pendingSummaries.forEach { summariesByEvent[keyOf(it)] = it.detached() }
        state.pendingOutputs.forEach { output ->
            outputsByEvent.getOrPut(keyOf(output)) { LinkedHashMap() }[output.outputIndex] = output.detached()
        }
    }

    public fun acceptV2(page: ValidatedPrivacyScanPageV2): List<CompletedPrivacyScanEvent> {
        require(page.format == ClairveilNoteFormat.AUDIT_V2)
        return collect(page.page)
    }

    internal fun restoreV2(state: PrivacyScanValidationStateSnapshotV2, cursor: PrivacyScanCursorV1) {
        require(state.pendingSummaries.size <= 1) { "Only the cursor event can be incomplete" }
        val summary = state.pendingSummaries.singleOrNull()
        if (summary == null) {
            require(state.pendingOutputs.isEmpty() && state.batchSelfViewByEvent.isEmpty())
        } else {
            V2PrivacyScanContract.validate(summary)
            require(summary.height == cursor.height && summary.globalSequence == cursor.globalSequence)
            val outputs = state.pendingOutputs.sortedBy { it.outputIndex }
            require(outputs.size == cursor.outputIndex + 1 && outputs.size < summary.outputCount)
            outputs.forEachIndexed { index, output ->
                require(output.outputIndex == index)
                V2PrivacyScanContract.validate(output, summary)
            }
            val batch = summary.eventType == "batch_transfer"
            require(state.batchSelfViewByEvent.size == if (batch) 1 else 0)
            if (batch) {
                val entry = state.batchSelfViewByEvent.single()
                require(entry.eventKey == "${summary.height}/${summary.globalSequence}")
                require(outputs.all { it.selfViewDisclosurePayload.isNotEmpty() == entry.selfViewEnabled })
            }
        }
        restore(state)
    }

    private fun collect(page: PrivacyScanPageV2): List<CompletedPrivacyScanEvent> {
        page.summaries.forEach { summary ->
            val prior = summariesByEvent.put(keyOf(summary), summary)
            clairveilRequire(
                prior == null || (
                    prior.txHash.contentEquals(summary.txHash) && prior.auditTargetPubKey.contentEquals(summary.auditTargetPubKey) &&
                        prior.effectId.contentEquals(summary.effectId) &&
                        prior.copy(txHash = summary.txHash, auditTargetPubKey = summary.auditTargetPubKey, effectId = summary.effectId) == summary
                    ),
                ClairveilErrorCode.MALFORMED_RESPONSE
            ) {
                "Privacy scan summary changed between pages"
            }
        }
        page.outputs.forEach { output ->
            outputsByEvent
                .getOrPut(keyOf(output)) { LinkedHashMap() }[output.outputIndex] = output
        }

        val events = mutableListOf<CompletedPrivacyScanEvent>()
        val completedKeys = mutableListOf<PrivacyScanEventKey>()
        summariesByEvent.forEach { (key, summary) ->
            val eventOutputs = outputsByEvent[key].orEmpty().values.sortedBy { it.outputIndex }
            val complete = summary.outputCount == 0 || eventOutputs.size >= summary.outputCount
            if (complete) {
                events += CompletedPrivacyScanEvent(summary, eventOutputs)
                completedKeys += key
            }
        }
        completedKeys.forEach { key ->
            summariesByEvent.remove(key)
            outputsByEvent.remove(key)
        }
        if (!page.hasMore && (summariesByEvent.isNotEmpty() || outputsByEvent.isNotEmpty())) {
            throw ClairveilException(
                ClairveilErrorCode.MALFORMED_RESPONSE,
                "Privacy scan v2 ended with incomplete event outputs"
            )
        }
        return events
    }
}
