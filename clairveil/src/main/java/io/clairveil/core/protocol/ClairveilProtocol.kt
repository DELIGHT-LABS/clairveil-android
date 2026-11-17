package io.clairveil.core.protocol

public object ClairveilProtocol {
    public const val SHIELDED_ADDRESS_VERSION: Int = 1
    public const val PRIVACY_SCAN_SCHEMA_VERSION: String = "privacy-scan-v2"
    public const val VIEW_TAG_LENGTH: Int = 2
    public const val BATCH_TRANSFER_MAX_OUTPUTS: Int = 32

    public const val EVENT_BATCH_TRANSFER: String = "batch_transfer"
}
