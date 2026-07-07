package io.clairveil.core

public data class CommitmentInfo(
    public val found: Boolean,
    public val leafIndex: Long? = null
)

public data class NullifierStatus(
    public val nullifier: Bytes32,
    public val used: Boolean
)

public data class PrivacyEventAttribute(
    public val key: String,
    public val value: String
)

public data class PrivacyEvent(
    public val sequence: Long,
    public val height: Long,
    public val txHashHex: String,
    public val eventType: String,
    public val attributes: List<PrivacyEventAttribute> = emptyList()
)

public data class PrivacyEventsPage(
    public val events: List<PrivacyEvent>,
    public val page: Long,
    public val limit: Int,
    public val hasMore: Boolean
)

public data class ScanOutput(
    public val outputIndex: Int,
    public val commitment: Bytes32?,
    public val encryptedNoteHex: String? = null,
    public val cipherTextHex: String? = null,
    public val viewTag: ByteArray? = null,
    public val leafIndexFound: Boolean = false,
    public val leafIndex: Long? = null
) {
    init {
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Scan output index must be non-negative"
        }
        clairveilRequire(
            viewTag == null || viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH,
            ClairveilErrorCode.INVALID_EVENT
        ) {
            "Scan output view tag must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
    }
}

public data class ScanEvent(
    public val sequence: Long,
    public val height: Long,
    public val txHashHex: String,
    public val eventType: String,
    public val outputs: List<ScanOutput> = emptyList(),
    public val nullifiers: List<Bytes32> = emptyList()
)

public data class ScanEventsPage(
    public val events: List<ScanEvent>,
    public val nextCursor: ScanCursor,
    public val limit: Int,
    public val hasMore: Boolean,
    public val scanFormatVersion: Int = ClairveilProtocol.SCAN_FORMAT_VERSION,
    public val viewTagVersion: Int = ClairveilProtocol.VIEW_TAG_VERSION
) {
    init {
        clairveilRequire(scanFormatVersion == ClairveilProtocol.SCAN_FORMAT_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported scan format version $scanFormatVersion"
        }
        clairveilRequire(viewTagVersion == ClairveilProtocol.VIEW_TAG_VERSION, ClairveilErrorCode.UNSUPPORTED_VIEW_TAG_VERSION) {
            "Unsupported view tag version $viewTagVersion"
        }
    }
}

public data class AuditConfig(
    public val auditMasterPubKeyHex: String
)

public data class DisclosureConfig(
    public val payloadVersion: String,
    public val auditDisclosureRequired: Boolean,
    public val supportedUserPolicies: List<String>,
    public val supportedUserModes: List<String>
)

public data class CircuitArtifact(
    public val circuitId: String,
    public val artifactType: String,
    public val filename: String,
    public val checksumEnv: String,
    public val sha256: String
)

public data class CircuitConfig(
    public val schemaVersion: String,
    public val activeSetId: String,
    public val curve: String,
    public val manifestFile: String,
    public val manifestAvailable: Boolean,
    public val checksumSource: String,
    public val generatedAt: String,
    public val artifacts: List<CircuitArtifact> = emptyList()
)

public data class ReserveState(
    public val denom: String,
    public val moduleBalance: String,
    public val totalDeposited: String,
    public val totalWithdrawn: String,
    public val expectedModuleBalance: String,
    public val invariantHolds: Boolean
)
