package io.clairveil.core

public object ClairveilProtocol {
    public const val NOTE_VERSION: String = "v1"
    public const val SHIELDED_ADDRESS_VERSION: Int = 1
    public const val TRANSFER_PAYLOAD_VERSION: String = "v3"
    public const val WITHDRAW_PAYLOAD_VERSION: String = "v1"
    public const val DISCLOSURE_PAYLOAD_VERSION: String = "v4"
    public const val PROVER_REQUEST_VERSION: String = "v1"
    public const val PROVER_RESPONSE_VERSION: String = "v1"
    public const val SCAN_FORMAT_VERSION: Int = 1
    public const val PRIVACY_SCAN_SCHEMA_VERSION: String = "privacy-scan-v2"
    public const val VIEW_TAG_VERSION: Int = 1
    public const val VIEW_TAG_LENGTH: Int = 2

    public const val EVENT_DEPOSIT: String = "deposit"
    public const val EVENT_SHIELDED_TRANSFER: String = "shielded_transfer"
    public const val EVENT_BATCH_TRANSFER: String = "batch_transfer"
    public const val EVENT_WITHDRAW: String = "withdraw"

    public const val MSG_DEPOSIT_TYPE_URL: String = "/clairveil.privacy.v1.MsgDeposit"
    public const val MSG_TRANSFER_TYPE_URL: String = "/clairveil.privacy.v1.MsgTransfer"
    public const val MSG_WITHDRAW_TYPE_URL: String = "/clairveil.privacy.v1.MsgWithdraw"
}
