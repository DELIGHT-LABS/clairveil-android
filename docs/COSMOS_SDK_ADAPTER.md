# Cosmos signing and submission

[한국어](COSMOS_SDK_ADAPTER_KR.md) · [Wallet integration](WALLET_API.md)

Connect the wallet’s existing signer to `ClairveilCosmosClient`. The host supplies the REST origin, chain ID, address prefix, denomination, fee and gas limit.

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

The adapter checks the network, active audit key, expiry and input spend status before and after signing. It compares the node’s acceptance hash with the SHA-256 of the signed `TxRaw` and records it **before** polling. Confirmation requires a matching committed transaction with a positive height and `code = 0`. On a timeout, reconcile the existing hash; do not sign again.

Custom implementations of `ClairveilCosmosApi` must support height-pinned reads and the acceptance callback. The `/clairveil/privacy/v1` prefix on a read endpoint is independent of the V2 transaction format. [Read contract](V2_RUNTIME_AND_SCAN.md) · [Local node walkthrough](COSMOS_V2_LOCAL_E2E.md)
