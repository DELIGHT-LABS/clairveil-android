# Connect a wallet

[한국어](WALLET_API_KR.md) · [Install the SDK](DISTRIBUTION_AND_R8.md) · [Sample integration](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt)

This guide targets Android SDK `0.2.0`. For the older package, see the [0.1.0 wallet guide](https://github.com/DELIGHT-LABS/clairveil-android/blob/0.1.0/docs/WALLET_API.md).

Start with balances. Add proving and signing only when the user wants to transact. The examples run in a coroutine for **one unlocked account**. Names such as `signRootMessage`, `journal`, `reviewBeforeSigning` and `relay` are your app's integrations, not SDK services.

## 1. Open the same shielded account

A transparent address alone cannot decrypt a note (a private payment record). Unlock the existing privacy root, or derive it through the account signer. For Cosmos:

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

`signRootMessage` must reproduce the wallet's original signing convention for these exact bytes. It is **not** a transaction signature. Treat the root signature as a secret; never log it. For a signer that cannot reproduce it, securely back up the original root. Test restoration against the same shielded address. For an EVM wallet originally derived from a raw Keccak-256 signature, use `ClairveilEvmAccounts.deriveFromRecoverableRootSignature()` with the compressed public key and the 65-byte signature (not a personal-sign signature). Keep `deriveFromRootSignature()` for existing compact-signature wallets: switching conventions changes the protected account. Close `material` on lock.

## 2. Show a balance

| Provide once per account | Where it comes from |
| --- | --- |
| `restEndpoint`, `network`, `canonicalDenom` | Your network selector. Use a privacy REST origin, not the EVM RPC URL. Pin the chain ID, nonce, initial height and circuit identity from an independently authenticated deployment. |
| `notes`, `recovery` | An encrypted, account-scoped note store and a note decryption backend. For a disposable local read only: `InMemoryClairveilNoteStore()` and `V2NoteCipher()`. |
| `index` | The same `ClairveilReservationIndex` you use for spending. Omit it only if you do not need a spendable total. |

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

When `snapshot.availableNotes` is non-null, it contains only verified, unreserved notes at that same height. Pass their amounts to `ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal)` to display the helper steps. A preview does not reserve inputs, sign or submit.

An unreachable or wrong-chain node is an error; label an older displayed balance as stale. Transparent balances use your ordinary chain API. No signer, prover or ABI is needed to read. [All-asset restore and persistence](WALLET_RECOVERY.md)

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

Use the existing [Cosmos signer](COSMOS_SDK_ADAPTER.md) or [EVM signer and deployment ABI](EVM_PRECOMPILE.md). Both give you a `ClairveilWallet`, which is already a reader. The app sets fees and gas. Its journal must persist the operation **before** returning the observer.

For a local test, load the matching manifest and four verification keys with `AuditVerifierArtifacts.load(..., allowDevelopmentArtifacts = true)` and use `JvmClairveilCryptography.forDevelopmentOnly()`. The loader accepts only development artifacts with explicit opt-in. A different prover URL does not make this a production setup. [Prover trust and artifacts](V2_PROVER.md)

## 4. Approve one transaction

The example below uses a direct deposit. For a transfer or a withdrawal that may need several signatures, see [the approval and restart example](WALLET_REFRESH.md).

Prepare only after the user has agreed to disclose the necessary private inputs to the trusted prover. Amounts are integer base units; expiry is an absolute Unix time in seconds.

```kotlin
wallet.prepareDeposit(asset, amount, expiresAtUnix).use { step ->
    if (!reviewBeforeSigning(step)) return@use
    val included = step.submit()
    journal.saveIncluded(step.operationId, included)
}
```

Review the action, recipients, amounts, fee payer, fee, change, expiry and disclosure before signing. Declining discards an unused preparation. A verified receipt and a refreshed shielded balance are separate results.

| Intent | Call | What matters |
| --- | --- | --- |
| Deposit | `prepareDeposit(asset, amount, expiresAtUnix)` | The funding signer pays the principal. |
| Transfer | `prepareTransferStep(payment, expiresAtUnix)` | Use a shielded recipient; a zero-note or merge step may come first. |
| Batch | `prepareBatchTransfer(payments, expiresAtUnix)` | One proof; one asset, up to 16 inputs and 32 outputs **including change**. No fallback loop. |
| Withdraw | `prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix)` | Use a transparent recipient. Preparing an exact note may need a user-paid transaction. |

## 5. Sponsor only the final withdrawal

Helpers are always user-paid. Only a final withdrawal can be handed to the app's authenticated relay. **Before** `step.handoff()`, durably record the expected event, fee payer, call digest and a stable relay request ID. Submit and recover using that same ID. An export or timeout is not a receipt; it does not return signing authority. [Complete example](WALLET_REFRESH.md) · [Storage and recovery](WALLET_RECOVERY.md)
