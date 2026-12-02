# Connect a wallet

[한국어](WALLET_API_KR.md) · [Install the SDK](DISTRIBUTION_AND_R8.md) · [Sample integration](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt)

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

Before planning a spend, refresh until the available balance is known. **Get consent before calling a prepare method:** the trusted prover receives private inputs. A later signing prompt does not undo that disclosure. Amounts are integer base units; expiry is an absolute Unix time in seconds.

```kotlin
val payment = TransferRecipient(shieldedRecipient, asset, BaseUnits.of(10))
val expiresAtUnix = System.currentTimeMillis() / 1000 + 300
val needsAnotherStep = wallet.prepareTransferStep(payment, expiresAtUnix).use { step ->
    if (!reviewBeforeSigning(step)) return@use false
    val result = step.submit()
    showTransaction(result.txHash)
    step.requiresAnotherStep
}
val after = wallet.refreshBalance(asset)
```

Your review UI should show the action, actual payer, fee, recipients, amounts, change, expiry and each output's Disclosure setting. If the user declines, `use` discards the unused step. If `needsAnotherStep` is true, finish the scan and offer the **next** transaction for separate approval. A confirmed receipt alone does not credit a note.

| Intent | Call | What matters |
| --- | --- | --- |
| Deposit | `prepareDeposit(asset, amount, expiresAtUnix)` | The funding signer pays the principal. |
| Transfer | `prepareTransferStep(payment, expiresAtUnix)` | Use a shielded recipient; a zero-note or merge step may come first. |
| Batch | `prepareBatchTransfer(payments, expiresAtUnix)` | One proof; one asset, up to 16 inputs and 32 outputs **including change**. No fallback loop. |
| Withdraw | `prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix)` | Use a transparent recipient. Preparing an exact note may need a user-paid transaction. |

## 5. Sponsor only the final withdrawal

```kotlin
wallet.prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix, relayed = true).use { step ->
    if (!reviewBeforeSigning(step)) return@use
    if (step.canRelay) relay.deliver(step.operationId, step.handoff()) else step.submit()
}
```

`relay.deliver` is your authenticated service, not an SDK endpoint. Helpers are signed and paid by the user. The relayer signs and pays only the final withdrawal; it never receives the note. After `handoff()`, a timeout does **not** return signing authority. Look up the same operation and reconcile. [Storage, timeouts and migration](WALLET_RECOVERY.md)

For a relay accepting the `audit-withdraw-v2` JSON format, persist the approved event, fee payer, call digest and a stable relay request ID **before** handoff. After approval, encode the returned proof with `AuditWithdrawV2Artifact.encode(step.handoff(), asset, accountPrefix)`. Send those bytes over your authenticated relay transport, clear the buffer after use, and use the saved request ID to look up an ambiguous response. Never send a note, spending key or witness to the relayer.
