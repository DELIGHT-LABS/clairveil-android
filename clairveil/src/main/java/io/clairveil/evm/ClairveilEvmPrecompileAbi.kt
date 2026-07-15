package io.clairveil.evm

import io.clairveil.core.Hex

public object ClairveilEvmPrecompileAbi {
    public const val PRIVACY_PRECOMPILE_ADDRESS: String = "0x100000000000000000000000000000000000000b"

    public const val DEPOSIT_SIGNATURE: String = "deposit((string,bytes,bytes))"

    // Future Maroo precompile shape once deposit proof support lands on the deposit tuple.
    public const val DEPOSIT_SIGNATURE_WITH_PROOF: String = "deposit((string,bytes,bytes,bytes))"
    public const val TRANSFER_SIGNATURE: String =
        "transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes))"
    public const val WITHDRAW_SIGNATURE: String =
        "withdraw((bytes,bytes,bytes,bytes,bytes,string,address,string,uint64))"

    public const val PRIVACY_DEPOSIT_EVENT: String = "PrivacyDeposit(address,string,bytes)"
    public const val PRIVACY_TRANSFER_EVENT: String = "PrivacyTransfer(address,bytes)"
    public const val PRIVACY_WITHDRAW_EVENT: String = "PrivacyWithdraw(address,address,string)"

    private val depositSelectorBytes = EvmAbi.selector(DEPOSIT_SIGNATURE)
    private val depositWithProofSelectorBytes = EvmAbi.selector(DEPOSIT_SIGNATURE_WITH_PROOF)
    private val transferSelectorBytes = EvmAbi.selector(TRANSFER_SIGNATURE)
    private val withdrawSelectorBytes = EvmAbi.selector(WITHDRAW_SIGNATURE)
    private val depositEventTopicBytes = EvmAbi.topic(PRIVACY_DEPOSIT_EVENT)
    private val transferEventTopicBytes = EvmAbi.topic(PRIVACY_TRANSFER_EVENT)
    private val withdrawEventTopicBytes = EvmAbi.topic(PRIVACY_WITHDRAW_EVENT)

    public val depositSelector: ByteArray get() = depositSelectorBytes.copyOf()
    public val depositWithProofSelector: ByteArray get() = depositWithProofSelectorBytes.copyOf()
    public val transferSelector: ByteArray get() = transferSelectorBytes.copyOf()
    public val withdrawSelector: ByteArray get() = withdrawSelectorBytes.copyOf()

    public val depositSelectorHex: String get() = Hex.encode(depositSelectorBytes)
    public val depositWithProofSelectorHex: String get() = Hex.encode(depositWithProofSelectorBytes)
    public val transferSelectorHex: String get() = Hex.encode(transferSelectorBytes)
    public val withdrawSelectorHex: String get() = Hex.encode(withdrawSelectorBytes)

    public val depositEventTopic: ByteArray get() = depositEventTopicBytes.copyOf()
    public val transferEventTopic: ByteArray get() = transferEventTopicBytes.copyOf()
    public val withdrawEventTopic: ByteArray get() = withdrawEventTopicBytes.copyOf()

    public val depositEventTopicHex: String get() = Hex.encode(depositEventTopicBytes)
    public val transferEventTopicHex: String get() = Hex.encode(transferEventTopicBytes)
    public val withdrawEventTopicHex: String get() = Hex.encode(withdrawEventTopicBytes)
}
