package io.clairveil.evm

import io.clairveil.core.Hex

public object ClairveilEvmPrecompileAbi {
    public const val PRIVACY_PRECOMPILE_ADDRESS: String = "0x100000000000000000000000000000000000000b"

    public const val DEPOSIT_SIGNATURE: String = "deposit((bytes,bytes,bytes))"
    public const val LEGACY_DEPOSIT_SIGNATURE: String = "deposit((string,bytes,bytes))"

    @Deprecated("Use DEPOSIT_SIGNATURE. The current EVM deposit ABI carries amount through tx value.")
    public const val DEPOSIT_SIGNATURE_WITH_PROOF: String = "deposit((string,bytes,bytes,bytes))"
    public const val TRANSFER_SIGNATURE: String =
        "transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64))"
    public const val TRANSFER_WITH_AUTHORIZATION_SIGNATURE: String =
        "transferWithAuthorization((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))"
    public const val LEGACY_TRANSFER_SIGNATURE: String =
        "transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes))"
    public const val WITHDRAW_SIGNATURE: String =
        "withdraw((bytes,bytes,bytes,string,address,string,uint64))"
    public const val WITHDRAW_WITH_AUTHORIZATION_SIGNATURE: String =
        "withdrawWithAuthorization((bytes,bytes,bytes,string,address,string,uint64),(address,address,uint256,uint64,uint8,bytes))"
    public const val LEGACY_WITHDRAW_SIGNATURE: String =
        "withdraw((bytes,bytes,bytes,bytes,bytes,string,address,string,uint64))"
    public const val BATCH_TRANSFER_SIGNATURE: String =
        "batchTransfer(bytes32,(bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64)[])"
    public const val BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE: String =
        "batchTransferWithAuthorization(bytes32,((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))[])"
    public const val SINGLE_PROOF_BATCH_TRANSFER_SIGNATURE: String =
        "singleProofBatchTransfer((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64))"
    public const val SINGLE_PROOF_BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE: String =
        "singleProofBatchTransferWithAuthorization((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))"

    public const val PRIVACY_DEPOSIT_EVENT: String = "PrivacyDeposit(address,address,string,bytes)"
    public const val PRIVACY_TRANSFER_EVENT: String = "PrivacyTransfer(address,address,bytes)"
    public const val PRIVACY_WITHDRAW_EVENT: String = "PrivacyWithdraw(address,address,address,string)"
    public const val PRIVACY_SINGLE_PROOF_BATCH_TRANSFER_EVENT: String =
        "PrivacySingleProofBatchTransfer(address,address,bytes32,bytes,uint8,uint8)"
    public const val PRIVACY_BATCH_TRANSFER_ITEM_EVENT: String =
        "PrivacyBatchTransferItem(address,address,bytes32,uint64,bytes32,bytes)"

    private val depositSelectorBytes = EvmAbi.selector(DEPOSIT_SIGNATURE)
    private val legacyDepositSelectorBytes = EvmAbi.selector(LEGACY_DEPOSIT_SIGNATURE)
    private val depositWithProofSelectorBytes = EvmAbi.selector(DEPOSIT_SIGNATURE_WITH_PROOF)
    private val transferSelectorBytes = EvmAbi.selector(TRANSFER_SIGNATURE)
    private val transferWithAuthorizationSelectorBytes = EvmAbi.selector(TRANSFER_WITH_AUTHORIZATION_SIGNATURE)
    private val legacyTransferSelectorBytes = EvmAbi.selector(LEGACY_TRANSFER_SIGNATURE)
    private val withdrawSelectorBytes = EvmAbi.selector(WITHDRAW_SIGNATURE)
    private val withdrawWithAuthorizationSelectorBytes = EvmAbi.selector(WITHDRAW_WITH_AUTHORIZATION_SIGNATURE)
    private val legacyWithdrawSelectorBytes = EvmAbi.selector(LEGACY_WITHDRAW_SIGNATURE)
    private val batchTransferSelectorBytes = EvmAbi.selector(BATCH_TRANSFER_SIGNATURE)
    private val batchTransferWithAuthorizationSelectorBytes = EvmAbi.selector(BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE)
    private val singleProofBatchTransferSelectorBytes = EvmAbi.selector(SINGLE_PROOF_BATCH_TRANSFER_SIGNATURE)
    private val singleProofBatchTransferWithAuthorizationSelectorBytes =
        EvmAbi.selector(SINGLE_PROOF_BATCH_TRANSFER_WITH_AUTHORIZATION_SIGNATURE)
    private val depositEventTopicBytes = EvmAbi.topic(PRIVACY_DEPOSIT_EVENT)
    private val transferEventTopicBytes = EvmAbi.topic(PRIVACY_TRANSFER_EVENT)
    private val withdrawEventTopicBytes = EvmAbi.topic(PRIVACY_WITHDRAW_EVENT)
    private val singleProofBatchTransferEventTopicBytes = EvmAbi.topic(PRIVACY_SINGLE_PROOF_BATCH_TRANSFER_EVENT)
    private val batchTransferItemEventTopicBytes = EvmAbi.topic(PRIVACY_BATCH_TRANSFER_ITEM_EVENT)

    public val depositSelector: ByteArray get() = depositSelectorBytes.copyOf()
    public val legacyDepositSelector: ByteArray get() = legacyDepositSelectorBytes.copyOf()
    public val depositWithProofSelector: ByteArray get() = depositWithProofSelectorBytes.copyOf()
    public val transferSelector: ByteArray get() = transferSelectorBytes.copyOf()
    public val transferWithAuthorizationSelector: ByteArray get() = transferWithAuthorizationSelectorBytes.copyOf()
    public val legacyTransferSelector: ByteArray get() = legacyTransferSelectorBytes.copyOf()
    public val withdrawSelector: ByteArray get() = withdrawSelectorBytes.copyOf()
    public val withdrawWithAuthorizationSelector: ByteArray get() = withdrawWithAuthorizationSelectorBytes.copyOf()
    public val legacyWithdrawSelector: ByteArray get() = legacyWithdrawSelectorBytes.copyOf()
    public val batchTransferSelector: ByteArray get() = batchTransferSelectorBytes.copyOf()
    public val batchTransferWithAuthorizationSelector: ByteArray get() = batchTransferWithAuthorizationSelectorBytes.copyOf()
    public val singleProofBatchTransferSelector: ByteArray get() = singleProofBatchTransferSelectorBytes.copyOf()
    public val singleProofBatchTransferWithAuthorizationSelector: ByteArray get() =
        singleProofBatchTransferWithAuthorizationSelectorBytes.copyOf()

    public val depositSelectorHex: String get() = Hex.encode(depositSelectorBytes)
    public val legacyDepositSelectorHex: String get() = Hex.encode(legacyDepositSelectorBytes)
    public val depositWithProofSelectorHex: String get() = Hex.encode(depositWithProofSelectorBytes)
    public val transferSelectorHex: String get() = Hex.encode(transferSelectorBytes)
    public val transferWithAuthorizationSelectorHex: String get() = Hex.encode(transferWithAuthorizationSelectorBytes)
    public val legacyTransferSelectorHex: String get() = Hex.encode(legacyTransferSelectorBytes)
    public val withdrawSelectorHex: String get() = Hex.encode(withdrawSelectorBytes)
    public val withdrawWithAuthorizationSelectorHex: String get() = Hex.encode(withdrawWithAuthorizationSelectorBytes)
    public val legacyWithdrawSelectorHex: String get() = Hex.encode(legacyWithdrawSelectorBytes)
    public val batchTransferSelectorHex: String get() = Hex.encode(batchTransferSelectorBytes)
    public val batchTransferWithAuthorizationSelectorHex: String get() = Hex.encode(batchTransferWithAuthorizationSelectorBytes)
    public val singleProofBatchTransferSelectorHex: String get() = Hex.encode(singleProofBatchTransferSelectorBytes)
    public val singleProofBatchTransferWithAuthorizationSelectorHex: String get() =
        Hex.encode(singleProofBatchTransferWithAuthorizationSelectorBytes)

    public val depositEventTopic: ByteArray get() = depositEventTopicBytes.copyOf()
    public val transferEventTopic: ByteArray get() = transferEventTopicBytes.copyOf()
    public val withdrawEventTopic: ByteArray get() = withdrawEventTopicBytes.copyOf()
    public val singleProofBatchTransferEventTopic: ByteArray get() = singleProofBatchTransferEventTopicBytes.copyOf()
    public val batchTransferItemEventTopic: ByteArray get() = batchTransferItemEventTopicBytes.copyOf()

    public val depositEventTopicHex: String get() = Hex.encode(depositEventTopicBytes)
    public val transferEventTopicHex: String get() = Hex.encode(transferEventTopicBytes)
    public val withdrawEventTopicHex: String get() = Hex.encode(withdrawEventTopicBytes)
    public val singleProofBatchTransferEventTopicHex: String get() = Hex.encode(singleProofBatchTransferEventTopicBytes)
    public val batchTransferItemEventTopicHex: String get() = Hex.encode(batchTransferItemEventTopicBytes)
}
