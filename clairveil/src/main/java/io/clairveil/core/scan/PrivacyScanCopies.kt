package io.clairveil.core.scan

internal fun PrivacyScanSummaryV2.detached(): PrivacyScanSummaryV2 = copy(
    txHash = txHash.copyOf(),
    nullifiers = nullifiers.toList(),
    auditTargetPubKey = auditTargetPubKey.copyOf(),
    effectId = effectId.copyOf()
)

internal fun PrivacyScanOutputV2.detached(): PrivacyScanOutputV2 = copy(
    effectId = effectId.copyOf(), ciphertext = ciphertext.copyOf(), encryptedNote = encryptedNote.copyOf(), viewTag = viewTag.copyOf(),
    userDisclosureDigest = userDisclosureDigest.copyOf(), userDisclosureTargetPubKey = userDisclosureTargetPubKey.copyOf(),
    userDisclosurePayload = userDisclosurePayload.copyOf(), fullDisclosureDigest = fullDisclosureDigest.copyOf(),
    auditDisclosurePayload = auditDisclosurePayload.copyOf(), selfViewDisclosurePayload = selfViewDisclosurePayload.copyOf(),
    auditTargetPubKey = auditTargetPubKey.copyOf(), txHash = txHash.copyOf()
)

internal fun PrivacyScanPageV2.detached(): PrivacyScanPageV2 = copy(
    summaries = summaries.map { it.detached() },
    outputs = outputs.map { it.detached() },
    nextCursor = nextCursor.copy(eventTypes = nextCursor.eventTypes.toList())
)

internal fun PrivacyScanValidationStateSnapshotV2.detached(): PrivacyScanValidationStateSnapshotV2 = copy(
    pendingSummaries = pendingSummaries.map { it.detached() },
    pendingOutputs = pendingOutputs.map { it.detached() },
    batchSelfViewByEvent = batchSelfViewByEvent.toList()
)
