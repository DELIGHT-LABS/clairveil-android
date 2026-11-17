package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.protocol.ClairveilProtocol
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public data class PrivacyScanSummaryV2(
    public val globalSequence: Long,
    public val height: Long,
    public val txHash: ByteArray = ByteArray(0),
    public val eventType: String,
    public val nullifiers: List<Bytes32> = emptyList(),
    public val outputCount: Int = 0,
    public val circuitSetId: String = "",
    public val payloadVersion: String = "",
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION,
    public val auditKeyId: String = "",
    public val auditTargetPubKey: ByteArray = ByteArray(0),
    public val effectId: ByteArray = ByteArray(0),
    public val auditEpoch: BigInteger = BigInteger.ZERO
) {
    init {
        require(auditEpoch.signum() >= 0 && auditEpoch.bitLength() <= 64)
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary sequence must be non-negative"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary height must be non-negative"
        }
        clairveilRequire(eventType.isNotBlank(), ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary event type must not be blank"
        }
        clairveilRequire(outputCount >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan summary output count must be non-negative"
        }
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
    }
}
