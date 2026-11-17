package io.clairveil.core.scan

public class PrivacyScanValidationStateV2 private constructor(
    private val batchSelfViewByEventMutable: LinkedHashMap<String, Boolean>
) {
    public constructor() : this(LinkedHashMap())

    public val batchSelfViewByEvent: Map<String, Boolean>
        get() = batchSelfViewByEventMutable.toMap()

    public fun snapshot(): PrivacyScanValidationStateSnapshotV2 =
        PrivacyScanValidationStateSnapshotV2(
            batchSelfViewByEvent = batchSelfViewByEventMutable
                .map { (eventKey, selfViewEnabled) ->
                    PrivacyScanBatchSelfViewStateEntryV2(eventKey, selfViewEnabled)
                }
                .sortedBy { it.eventKey }
        )

    internal fun copyBatchSelfViewState(): LinkedHashMap<String, Boolean> =
        LinkedHashMap(batchSelfViewByEventMutable)

    internal fun replaceBatchSelfViewState(next: Map<String, Boolean>) {
        batchSelfViewByEventMutable.clear()
        batchSelfViewByEventMutable.putAll(next)
    }

    public companion object {
        public const val VERSION: String = "privacy-scan-validation-v2"

        public fun restore(snapshot: PrivacyScanValidationStateSnapshotV2): PrivacyScanValidationStateV2 {
            val state = LinkedHashMap<String, Boolean>()
            snapshot.batchSelfViewByEvent.forEach { entry ->
                state[entry.eventKey] = entry.selfViewEnabled
            }
            return PrivacyScanValidationStateV2(state)
        }
    }
}
