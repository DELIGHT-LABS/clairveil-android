package io.clairveil.core

public object ClairveilProtocol {
    public const val CLAIRVEIL_COMPATIBILITY_BASELINE: String = "v0.4.0"
    public const val NOTE_VERSION: String = "v1"
    public const val SHIELDED_ADDRESS_VERSION: Int = 1
    public const val TRANSFER_PAYLOAD_VERSION: String = "v5"
    public const val WITHDRAW_PAYLOAD_VERSION: String = "v2"
    public const val BATCH_TRANSFER_PAYLOAD_VERSION: String = "batch-transfer-payload-v1"
    public const val BATCH_TRANSFER_PROOF_VERSION: String = "batch-transfer-proof-v1"
    public const val FIXED_PAYLOAD_VERSION: String = "privacy-fixed-v1"
    public const val DISCLOSURE_PAYLOAD_VERSION: String = "v4"
    public const val PROVER_REQUEST_VERSION: String = "v2"
    public const val PROVER_RESPONSE_VERSION: String = "v2"
    public const val DEPOSIT_PROVER_REQUEST_VERSION: String = "v1"
    public const val DEPOSIT_PROVER_RESPONSE_VERSION: String = "v1"
    public const val TRANSFER_PROVER_REQUEST_VERSION: String = "v2"
    public const val TRANSFER_PROVER_RESPONSE_VERSION: String = "v2"
    public const val WITHDRAW_PROVER_REQUEST_VERSION: String = "v2"
    public const val WITHDRAW_PROVER_RESPONSE_VERSION: String = "v2"
    public const val BATCH_TRANSFER_PROVER_REQUEST_VERSION: String = "v1"
    public const val BATCH_TRANSFER_PROVER_RESPONSE_VERSION: String = "v1"
    public const val SCAN_FORMAT_VERSION: Int = 1
    public const val PRIVACY_SCAN_SCHEMA_VERSION: String = "privacy-scan-v2"
    public const val VIEW_TAG_VERSION: Int = 1
    public const val VIEW_TAG_LENGTH: Int = 2
    public const val ACTIVE_CIRCUIT_SET_ID: String = "privacy-note-v1"
    public const val BATCH_TRANSFER_CIRCUIT_ID: String = "batch-joinsplit-16x32-v1"
    public const val BATCH_TRANSFER_MAX_INPUTS: Int = 16
    public const val BATCH_TRANSFER_MAX_OUTPUTS: Int = 32

    public const val EVENT_DEPOSIT: String = "deposit"
    public const val EVENT_SHIELDED_TRANSFER: String = "shielded_transfer"
    public const val EVENT_BATCH_TRANSFER: String = "batch_transfer"
    public const val EVENT_WITHDRAW: String = "withdraw"

    public const val MSG_DEPOSIT_TYPE_URL: String = "/clairveil.privacy.v1.MsgDeposit"
    public const val MSG_TRANSFER_TYPE_URL: String = "/clairveil.privacy.v1.MsgTransfer"
    public const val MSG_WITHDRAW_TYPE_URL: String = "/clairveil.privacy.v1.MsgWithdraw"
    public const val MSG_BATCH_TRANSFER_TYPE_URL: String = "/clairveil.privacy.v1.MsgBatchTransfer"
}
