package io.clairveil.core.scan

import io.clairveil.core.error.ClairveilErrorCode
import io.clairveil.core.error.clairveilRequire
import io.clairveil.core.protocol.ClairveilProtocol
import io.clairveil.core.types.Bytes32
import java.math.BigInteger

public data class PrivacyScanOutputV2(
    public val globalSequence: Long,
    public val height: Long,
    public val outputIndex: Int,
    public val effectId: ByteArray = ByteArray(0),
    public val commitment: Bytes32? = null,
    public val ciphertext: ByteArray = ByteArray(0),
    public val encryptedNote: ByteArray = ByteArray(0),
    public val viewTag: ByteArray = ByteArray(0),
    public val leafIndex: Long? = null,
    public val leafIndexFound: Boolean = false,
    public val userPrivacyPolicy: Int = 0,
    public val userDisclosureMode: String = "",
    public val userDisclosureDigest: ByteArray = ByteArray(0),
    public val userDisclosureTargetPubKey: ByteArray = ByteArray(0),
    public val userDisclosurePayload: ByteArray = ByteArray(0),
    public val fullDisclosureDigest: ByteArray = ByteArray(0),
    public val auditDisclosurePayload: ByteArray = ByteArray(0),
    public val selfViewDisclosurePayload: ByteArray = ByteArray(0),
    public val circuitSetId: String = "",
    public val payloadVersion: String = "",
    public val scanSchemaVersion: String = ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION,
    public val auditKeyId: String = "",
    public val auditTargetPubKey: ByteArray = ByteArray(0),
    public val txHash: ByteArray = ByteArray(0),
    public val eventType: String,
    public val auditEpoch: BigInteger = BigInteger.ZERO
) {
    init {
        require(auditEpoch.signum() >= 0 && auditEpoch.bitLength() <= 64)
        clairveilRequire(globalSequence >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output sequence must be non-negative"
        }
        clairveilRequire(height >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output height must be non-negative"
        }
        clairveilRequire(outputIndex >= 0, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output index must be non-negative"
        }
        clairveilRequire(viewTag.isEmpty() || viewTag.size == ClairveilProtocol.VIEW_TAG_LENGTH, ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output view tag must be ${ClairveilProtocol.VIEW_TAG_LENGTH} bytes"
        }
        clairveilRequire(eventType.isNotBlank(), ClairveilErrorCode.INVALID_EVENT) {
            "Privacy scan output event type must not be blank"
        }
        clairveilRequire(scanSchemaVersion == ClairveilProtocol.PRIVACY_SCAN_SCHEMA_VERSION, ClairveilErrorCode.UNSUPPORTED_SCAN_FORMAT) {
            "Unsupported privacy scan schema version $scanSchemaVersion"
        }
    }
}
