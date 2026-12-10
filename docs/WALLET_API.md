# Connect a wallet

[한국어](WALLET_API_KR.md) · [Install the SDK](DISTRIBUTION_AND_R8.md) · [Sample integration](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt)

Run these coroutine examples for one unlocked account. Your app provides `signRootMessage`, `journal` and `reviewBeforeSigning`.

## 1. Open the same shielded account

Unlock the original privacy root or derive it with the account signer. For Cosmos:

```kotlin
val pub = signer.publicKey()
val message = ClairveilCosmosAccounts.rootSigningMessageForPublicKey(pub, config.accountPrefix)
val signature = signRootMessage(message)
val material = try {
    ClairveilCosmosAccounts.deriveFromRootSignature(
        pub, signature, config.accountPrefix, config.shieldedAddressPrefix, config.chainId
    )
} finally {
    signature.fill(0)
}
```

Sign these exact bytes using the wallet's original convention, not a transaction signature. Never log the root or signature. If the signer cannot reproduce the signature, back up the original root securely and verify the restored shielded address. Close `material` when the wallet locks.

For EVM raw Keccak-256 signatures, use `ClairveilEvmAccounts.deriveFromRecoverableRootSignature()` with the compressed public key and 65-byte signature, not a personal-sign signature. Keep `deriveFromRootSignature()` for existing compact-signature wallets; switching conventions changes the account.

## 2. Show a balance

| Provide once per account | Where it comes from |
| --- | --- |
| `restEndpoint`, `network`, `canonicalDenom` | Privacy REST origin (not EVM RPC), network and asset. Pin the chain ID, nonce, initial height and circuit identity from independently authenticated deployment settings. |
| `notes`, `recovery` | Encrypted account-scoped storage and a note decryption backend. For local tests only: `InMemoryClairveilNoteStore()` and `V2NoteCipher()`. |
| `index` | Use the same `ClairveilReservationIndex` as the spender, or omit it for on-chain totals only. |

```kotlin
val asset = AssetId(canonicalDenom)
val reader = ClairveilWalletReader.open(restEndpoint, network, material, notes, recovery, index)
val snapshot = reader.refreshBalance(asset, maxPages = 20)
```

| Result | What to show |
| --- | --- |
| `!snapshot.scanComplete` | Still scanning. Call again to resume the saved cursor. |
| `snapshot.unverifiedNoteCount > 0` | Some spent states are unknown. The verified sum is a lower bound. |
| Fully verified, no reservation index | `verifiedUnspent` is the on-chain total, not the available total. |
| `snapshot.available != null` | Spendable balance at `stateHeight`, excluding local reservations. **Only an actual zero means zero.** |

Mark a displayed balance as stale if refreshing fails. Reading requires neither a signer nor a prover. [Restore across all assets](WALLET_RECOVERY.md#after-restart).

To preview all required helpers, pass the amounts from `snapshot.availableNotes` to `ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal)`. Set `maxSteps` only if your app wants a limit; it includes the final input selection. A preview does not authorize spending.

## 3. Connect the signer and prover

```kotlin
val storage = ClairveilStorage(notes, index) { record -> journal.open(record) }
val proving = ClairveilProving(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    artifacts = pinnedArtifacts,
    cryptography = secretBackend
)
val wallet = ClairveilCosmosClient(config, signer).wallet(network, material, storage, proving)
```

Connect the [Cosmos signer](COSMOS_SDK_ADAPTER.md) or [EVM signer and deployment ABI](EVM_PRECOMPILE.md). Persist the [submission record](WALLET_RECOVERY.md#what-the-app-persists) before returning the observer.

The example uses a trusted remote prover. To keep the witness on the device, supply `OnDeviceAuditFieldProver` and its pinned artifacts to `ClairveilProving` instead. See the [batch-only setup](V2_PROVER.md#on-device-proving). Use `artifacts.enabledCircuits` to limit the actions you expose. Ordinary transfers can need both the transfer and deposit circuits; withdrawals without an exact note can need transfer and deposit helpers. A missing circuit never triggers remote proving or an alternative transaction.

For local tests, use `JvmClairveilCryptography.forDevelopmentOnly()` and explicitly opt in when loading the matching development manifest and verification keys. [Prover trust and artifacts](V2_PROVER.md).

## 4. Approve one transaction

If using a remote prover, get consent to send it private inputs **before** preparing. Use integer base units for amounts and Unix seconds for expiry.

```kotlin
wallet.prepareDeposit(asset, amount, expiresAtUnix).use { step ->
    if (!reviewBeforeSigning(step)) return@use
    val included = step.submit()
    journal.saveIncluded(step.operationId, included)
}
```

Review the action, recipients, amounts, fee payer, fee, change, expiry and disclosure before signing. Refresh the balance separately after inclusion.

| Intent | Call | What matters |
| --- | --- | --- |
| Deposit | `prepareDeposit(asset, amount, expiresAtUnix)` | The funding signer pays the principal. |
| Transfer | `prepareTransferStep(payment, expiresAtUnix)` | Use a shielded recipient; a zero-note or merge step may come first. |
| Batch | `prepareBatchTransfer(payments, expiresAtUnix)` | One asset, up to 16 inputs and 32 outputs **including change**. Not split automatically. |
| Withdraw | `prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix)` | Use a transparent recipient. Preparing an exact note may need a user-paid transaction. |

## 5. Sponsor only the final withdrawal

Helpers are user-paid. Only the final withdrawal can use an authenticated relay. See the [multi-step approval and relay example](WALLET_REFRESH.md#submit-one-approved-step-at-a-time) before calling `handoff()`.
