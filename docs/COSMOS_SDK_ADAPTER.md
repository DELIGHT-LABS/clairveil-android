# Cosmos Adapter

The adapter writes only `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer` and `MsgBatchTransfer`.
V1 writers and the switch to bypass deposit proofs have been removed.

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

Use the shared [wallet API](WALLET_API.md); do not build a second Cosmos planner/prover flow in the app.
The signer provides address, compressed secp256k1 public key and SIGN_MODE_DIRECT signature.
The SDK encodes the exact proof-bound public effect into TxBody/AuthInfo/SignDoc/TxRaw.
Fees/gas are host policy, not circuit-specific SDK constants.

The creator is the actual chain signer. Deposit principal must equal that signer; a relayer cannot fund a deposit
by replacing the proof-bound principal. Withdrawal recipient/amount/asset come from the verified effect, while
a relayer may sign the final withdrawal and pay its gas. Transfer/batch effects cannot be overridden during encoding.

Runtime/expiry/audit namespace and explicit unspent evidence are checked before and after signing.
Acceptance must equal the signed TxRaw SHA-256 and be journaled before receipt polling.
A committed matching height and code=0 are required. No write retry or V1 fallback exists.

`ClairveilCosmosApi` extends the common V2 query API and requires acceptance-aware broadcasting.
Read routes still under `/clairveil/privacy/v1` are current query contracts, not permission to submit V1 messages.
Custom transports must support snapshot-height queries.
[Transaction details](V2_TRANSACTIONS.md) and [validation](VALIDATION_SUMMARY.md) distinguish byte fixtures,
actual proof verification and live-chain E2E.
The [local E2E harness](COSMOS_V2_LOCAL_E2E.md) runs this adapter against real node/prover processes,
including user-paid helpers and a separately signed final relay withdrawal.
