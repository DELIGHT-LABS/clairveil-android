package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilError
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.note.ClairveilNoteFormat
import io.clairveil.core.protocol.ClairveilProtocol
import io.clairveil.core.scan.v2.V2PrivacyScanContract

public fun PrivacyScanPageV2.validateAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2? = null,
    format: ClairveilNoteFormat = ClairveilNoteFormat.AUDIT_V2
): PrivacyScanPageV2 {
    validatePrivacyScanPageAfter(after, validationState, format)
    return this
}

public fun PrivacyScanPageV2.asValidatedAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2? = null,
    format: ClairveilNoteFormat = ClairveilNoteFormat.AUDIT_V2
): ValidatedPrivacyScanPageV2 {
    require(format == ClairveilNoteFormat.AUDIT_V2)
    val owned = detached()
    owned.validatePrivacyScanPageAfter(after, validationState, format)
    return ValidatedPrivacyScanPageV2(owned, format)
}

private fun PrivacyScanPageV2.validatePrivacyScanPageAfter(
    after: PrivacyScanCursorV1,
    validationState: PrivacyScanValidationStateV2?,
    format: ClairveilNoteFormat
) {
    clairveilRequire(nextCursor.chainId == after.chainId, ClairveilErrorCode.MALFORMED_RESPONSE) { "Privacy scan changed chain ID" }
    val requestedOutputLimit = after.outputLimit ?: outputLimit.takeIf { it > 0 }
    val requestedEventLimit = after.eventLimit ?: eventLimit.takeIf { it > 0 }
    val requestedMaxEncodedBytes = after.maxEncodedBytes ?: maxEncodedBytes.takeIf { it > 0 }
    clairveilRequire(requestedOutputLimit == null || outputs.size <= requestedOutputLimit, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested output limit"
    }
    clairveilRequire(requestedEventLimit == null || scannedEventCount <= requestedEventLimit, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested event limit"
    }
    clairveilRequire(requestedMaxEncodedBytes == null || encodedBytes <= requestedMaxEncodedBytes, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan response exceeds requested byte limit"
    }

    val summariesByKey = LinkedHashMap<PrivacyScanEventKey, PrivacyScanSummaryV2>()
    var previousSummary: PrivacyScanCursorV1? = null
    summaries.forEach { summary ->
        V2PrivacyScanContract.validate(summary)
        val cursor = summary.summaryCursor(after.chainId)
        previousSummary?.let { previous ->
            clairveilRequire(cursor.compareTo(previous) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan summaries are not strictly ordered"
            }
        }
        previousSummary = cursor
        val key = keyOf(summary)
        clairveilRequire(key !in summariesByKey, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan summary is duplicated"
        }
        summariesByKey[key] = summary
    }

    var previousOutputCursor = after
    val seenOutputs = LinkedHashSet<Pair<PrivacyScanEventKey, Int>>()
    outputs.forEach { output ->
        val cursor = output.outputCursor(after.chainId)
        clairveilRequire(cursor.compareTo(previousOutputCursor) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan outputs are not strictly ordered after cursor"
        }
        val sameEvent = cursor.height == previousOutputCursor.height &&
            cursor.globalSequence == previousOutputCursor.globalSequence
        clairveilRequire(
            if (sameEvent) cursor.outputIndex == previousOutputCursor.outputIndex + 1 else cursor.outputIndex == 0,
            ClairveilErrorCode.MALFORMED_RESPONSE
        ) {
            "Privacy scan output cursor is not contiguous"
        }
        val key = keyOf(output)
        clairveilRequire(seenOutputs.add(key to output.outputIndex), ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan output cursor is duplicated"
        }
        val summary = summariesByKey[key]
            ?: clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan output has no page summary")
        V2PrivacyScanContract.validate(output, summary)
        previousOutputCursor = cursor
    }

    val nextBatchSelfViewState = validateBatchSelfViewDisclosurePage(validationState)
    clairveilRequire(nextCursor.compareTo(after) >= 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor regressed"
    }
    validatePrivacyScanNextCursor(after, summariesByKey)
    validateCompletedPrivacyScanPage(after)
    clairveilRequire(!hasMore || nextCursor.compareTo(after) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan has_more page did not advance cursor"
    }
    validationState?.replaceBatchSelfViewState(nextBatchSelfViewState)
}

private fun PrivacyScanSummaryV2.summaryCursor(chainId: String): PrivacyScanCursorV1 =
    PrivacyScanCursorV1(chainId = chainId, height = height, globalSequence = globalSequence)

private fun PrivacyScanOutputV2.outputCursor(chainId: String): PrivacyScanCursorV1 =
    PrivacyScanCursorV1(chainId = chainId, height = height, globalSequence = globalSequence, outputIndex = outputIndex)

private fun PrivacyScanPageV2.validatePrivacyScanNextCursor(
    after: PrivacyScanCursorV1,
    summariesByKey: Map<PrivacyScanEventKey, PrivacyScanSummaryV2>
) {
    if (outputs.isEmpty()) {
        if (nextCursor.compareTo(after) > 0 && after.eventTypes.none { it.isNotBlank() }) {
            validateZeroOutputCursorAdvance(after, nextCursor, summariesByKey)
        }
        return
    }

    val last = outputs.last()
    val lastCursor = last.outputCursor(after.chainId)
    when (nextCursor.compareTo(lastCursor)) {
        -1 -> clairveilError(ClairveilErrorCode.MALFORMED_RESPONSE, "Privacy scan next cursor precedes last output")
        0 -> return
    }
    val lastSummary = summariesByKey[keyOf(last)]
    clairveilRequire(lastSummary != null && last.outputIndex + 1 == lastSummary.outputCount, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advances past an incomplete output event"
    }
    validateZeroOutputCursorAdvance(lastCursor, nextCursor, summariesByKey)
}

private fun PrivacyScanPageV2.validateCompletedPrivacyScanPage(after: PrivacyScanCursorV1) {
    if (hasMore) return
    val outputsByEvent = outputs
        .groupBy(::keyOf)
        .mapValues { (_, eventOutputs) -> eventOutputs.map { it.outputIndex }.toSet() }
    val afterEvent = after.copy(outputIndex = 0)
    summaries.forEach { summary ->
        val summaryCursor = summary.summaryCursor(after.chainId)
        val comparison = summaryCursor.compareTo(afterEvent)
        clairveilRequire(comparison >= 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan completed page includes a summary before the cursor"
        }
        var firstRequiredIndex = 0
        if (comparison == 0) {
            if (after.outputIndex >= summary.outputCount - 1) return@forEach
            firstRequiredIndex = after.outputIndex + 1
        }
        val returned = outputsByEvent[keyOf(summary)].orEmpty()
        for (outputIndex in firstRequiredIndex until summary.outputCount) {
            clairveilRequire(outputIndex in returned, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan completed page omits an output from a summarized event"
            }
        }
    }
}

private fun PrivacyScanPageV2.validateBatchSelfViewDisclosurePage(
    validationState: PrivacyScanValidationStateV2?
): LinkedHashMap<String, Boolean> {
    val next = validationState?.copyBatchSelfViewState() ?: LinkedHashMap()
    outputs.forEach { output ->
        if (output.eventType.lowercase() != ClairveilProtocol.EVENT_BATCH_TRANSFER) return@forEach
        val key = output.validationEventKey()
        val selfViewEnabled = output.selfViewDisclosurePayload.isNotEmpty()
        val previous = next[key]
        clairveilRequire(previous == null || previous == selfViewEnabled, ClairveilErrorCode.MALFORMED_RESPONSE) {
            "Privacy scan batch self-view disclosure must be all-or-none"
        }
        next[key] = selfViewEnabled
    }
    summaries.forEach { summary ->
        if (summary.eventType.lowercase() != ClairveilProtocol.EVENT_BATCH_TRANSFER) return@forEach
        val key = summary.validationEventKey()
        if (outputs.any { keyOf(it) == keyOf(summary) && it.outputIndex == summary.outputCount - 1 }) {
            next.remove(key)
        }
    }
    return next
}

private fun PrivacyScanPageV2.validateZeroOutputCursorAdvance(
    from: PrivacyScanCursorV1,
    next: PrivacyScanCursorV1,
    summariesByKey: Map<PrivacyScanEventKey, PrivacyScanSummaryV2>
) {
    clairveilRequire(next.outputIndex == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance is not an event boundary"
    }
    val fromEvent = from.copy(outputIndex = 0)
    val nextEvent = next.copy(outputIndex = 0)
    clairveilRequire(nextEvent.compareTo(fromEvent) > 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance is not an event boundary"
    }
    val nextSummary = summariesByKey[PrivacyScanEventKey(next.height, next.globalSequence)]
    clairveilRequire(nextSummary != null && nextSummary.outputCount == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
        "Privacy scan next cursor advance lacks a zero-output summary"
    }
    summaries.forEach { summary ->
        val cursor = summary.summaryCursor(from.chainId)
        if (cursor.compareTo(fromEvent) > 0 && cursor.compareTo(nextEvent) <= 0) {
            clairveilRequire(summary.outputCount == 0, ClairveilErrorCode.MALFORMED_RESPONSE) {
                "Privacy scan next cursor skips an output-bearing summary"
            }
        }
    }
}

internal fun requirePrivacyScanValidationEventKey(value: String) {
    val parts = value.split("/")
    clairveilRequire(parts.size == 2, ClairveilErrorCode.INVALID_CURSOR) {
        "Privacy scan validation event key is invalid"
    }
    val height = parts[0].toLongOrNull()
    val sequence = parts[1].toLongOrNull()
    clairveilRequire(
        height != null && height >= 0 &&
            sequence != null && sequence > 0 &&
            parts[0] == height.toString() &&
            parts[1] == sequence.toString(),
        ClairveilErrorCode.INVALID_CURSOR
    ) {
        "Privacy scan validation event key is invalid"
    }
}

private fun PrivacyScanSummaryV2.validationEventKey(): String = "$height/$globalSequence"

private fun PrivacyScanOutputV2.validationEventKey(): String = "$height/$globalSequence"

internal fun keyOf(summary: PrivacyScanSummaryV2): PrivacyScanEventKey =
    PrivacyScanEventKey(summary.height, summary.globalSequence)

internal fun keyOf(output: PrivacyScanOutputV2): PrivacyScanEventKey =
    PrivacyScanEventKey(output.height, output.globalSequence)
