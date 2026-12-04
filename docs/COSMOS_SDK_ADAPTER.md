# Cosmos signing and submission

[한국어](COSMOS_SDK_ADAPTER_KR.md) · [Wallet integration](WALLET_API.md)

Connect the wallet’s existing signer to `ClairveilCosmosClient`.

```kotlin
val config = ClairveilCosmosConfig(
    restEndpoint = configuredRestOrigin,
    chainId = authenticatedChainId,
    accountPrefix = configuredPrefix,
    denom = configuredDenom,
    feeAmount = hostFee,
    gasLimit = hostGasLimit
)
val client = ClairveilCosmosClient(config, existingWalletSigner)
val wallet = client.wallet(network, material, storage, proving)
```

## Signing

The signer provides the account address, compressed secp256k1 public key and a `SIGN_MODE_DIRECT` signature. The SDK encodes the verified effects into one of four messages under `/clairveil.privacy.v2`: `MsgDeposit`, `MsgTransfer`, `MsgBatchTransfer` or `MsgWithdraw`. All four require a proof.

For a deposit, the signer must be the account funding the proof-bound amount. For a withdrawal, the proof fixes the recipient, amount and asset; a relayer may sign and pay the fee for the final withdrawal.

## Broadcasting

The adapter checks the network, active audit key, expiry and input spend status before and after
signing. Persist the expected hash (SHA-256 of the signed `TxRaw`) before broadcasting, and record
matching node acceptance before polling. Confirmation requires that hash, a positive committed
height and `code = 0`. On timeout, look up the original hash instead of signing again.

A custom `ClairveilCosmosApi` must support [height-pinned reads](V2_RUNTIME_AND_SCAN.md) and call
`onAccepted` before polling. The `/clairveil/privacy/v1` read prefix does not select the transaction
format. See the [local node walkthrough](COSMOS_V2_LOCAL_E2E.md).
