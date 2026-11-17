# Wallet Integration

## Contract

This SDK executes only the Clairveil v0.6.1 V2 audit-field contract. Earlier V1 privacy wire formats are
not supported. Current protocol strings containing v1 are not automatically legacy.

A chain client supplies the submission adapter. Both return the same `ClairveilWallet`.
Normal applications do not assemble snapshots, PI23, output blindings, witnesses, reservations or proof sessions.
Advanced low-level ports remain available for reviewed adapters and custom integrations.

Runnable references: [query-only integration](../app/src/test/java/io/clairveil/sample/preflight/SampleLocalProfileTest.kt), [connecting a signer and stores](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt), [durable journal](../app/src/main/java/io/clairveil/sample/data/SampleJournal.kt), [approval and relaying](../app/src/main/java/io/clairveil/sample/wallet/SampleTransactionRunner.kt).

## 1. Connect an Existing Account

Use `implementation(project(":clairveil"))` in this checkout, or `implementation("io.clairveil:clairveil-android:<published-version>")` from Maven. The upstream protocol version is not the Maven artifact version.

| Input | Obtain it from |
| --- | --- |
| `V2RuntimeTrust(chainId, networkNonce, initialHeight, circuitIdentity)` | Authenticated deployment configuration. The nonce identifies the network and the identity pins all four circuits. Do not trust settings first discovered from the node/prover being checked. |
| `restEndpoint`, `asset` | Your network selector: REST **origin**, and `AssetId(canonicalDenom)`, not a display symbol or the EVM RPC URL. A custom `ClairveilPrivacyReadApi` can replace REST. |
| `PrivacyMaterial` | The privacy identity for the selected account. Unlock the same material on restart; an ordinary address is not enough to decrypt deposits. |

For example, a Cosmos wallet can reuse its account's compressed public key. `signRootMessage` below is a **host** function: ask for authorization to sign these exact root-message bytes using the wallet's established deterministic signing convention. This is not a Cosmos SignDoc or a transaction approval.

```kotlin
val pub = existingWalletSigner.publicKey()
val message = ClairveilCosmosAccounts.rootSigningMessageForPublicKey(pub, cosmosConfig.accountPrefix)
val signature = signRootMessage(message)
val material = try {
    ClairveilCosmosAccounts.deriveFromRootSignature(
        pub, signature, cosmosConfig.accountPrefix, cosmosConfig.shieldedAddressPrefix, cosmosConfig.chainId
    )
} finally { signature.fill(0) }
```

You do not give the SDK your chain private key. The root signature itself **is secret**: changing the signature, its encoding or the signed bytes can produce another shielded wallet. Check restoration against a known shielded address. If the signer cannot reproduce the original signature, securely back up the original root. Wallets with an existing compatible root can instead use `RootSeed` and `ClairveilCore.derivePrivacyMaterial`. EVM uses `ClairveilEvmAccounts` with the original EVM address/public key and signing convention, not the Cosmos address derivation. Stop work and close `material` on account lock.

## 2. Show a Shielded Balance

```kotlin
val home = ClairveilWalletReader.open(
    restEndpoint = restEndpoint,
    network = network,
    material = material,
    notes = accountNotes,
    recovery = recovery,
    reservationIndex = accountIndex // Optional; omit for verified on-chain funds only.
)
val snapshot = home.refreshBalance(asset) // suspend; safe to call from a UI coroutine.
```

For a disposable first read, `accountNotes = InMemoryClairveilNoteStore()` and `recovery = V2NoteCipher()` require no signing/prover setup. In-memory notes lose their checkpoint on restart; the JVM cipher is a development implementation. In a wallet, reuse the same encrypted note partition and backend across screens. Reading is not a watch-only key mode: recovery currently needs unlocked `PrivacyMaterial`. The REST source is trusted for its chain view, not a light client.

| Snapshot | What the screen may show |
| --- | --- |
| `!scanComplete` | Still scanning. `refreshBalance(asset, maxPages = 20)` resumes the persisted cursor. Return control to the UI between bounded calls. |
| `unverifiedNoteCount > 0` | Some notes have no conclusive spent evidence. Retry the read; do not show an exact total. |
| `isFullyVerified && reserved == null` | `verifiedUnspent` is the on-chain unspent total. Without the wallet's reservation index the SDK deliberately does **not** supply an available balance. |
| `available != null` | Available at `stateHeight` after local reservations. Zero is a real result here. `reserved` is the verified unspent amount held back locally, not a fee. |

`verifiedUnspent` is a **lower bound** while verification/discovery is incomplete; never turn `available == null` into zero. Each refresh discovers notes and checks nullifiers against one committed height. The cursor can precede that height on quiet blocks. This snapshot is not authorization to spend. An unreachable/wrong-chain runtime throws; retain any previous value only as explicitly stale. Transparent bank/native balances remain a separate ordinary chain query.

For wallet restore before you know the asset denoms: call `home.synchronize(maxPages = ...)` until `hasMore` is false, then `home.knownNotes()` across all assets. The latter rechecks spent evidence but does not advance the cursor; unresolved assets retain their field ID until you map the denom. Use `home.runtime()` for network settings without a scan. Those are optional tools, not extra calls required before `refreshBalance`.

"Read-only" refers to the **chain**. Scans write recovered notes and the cursor to the local store and may reconcile spent reservations when an index is attached. Do not point a reader at a second, unrelated reservation store or let it adopt another account's note partition.

## 3. Enable Transactions

Construct one `ClairveilReservationIndex(durableReservationStore, persistentIndexKey)` for the account and share it between the reader and the spending integration. Configure the following once per account, **not** in every screen:

```kotlin
val storage = ClairveilStorage(
    notes = accountNotes,
    reservationIndex = accountIndex,
    journal = { record -> durableJournal.open(record) }
)
val proving = ClairveilProving(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    artifacts = independentlyPinnedArtifacts,
    cryptography = reviewedSecretBackend
)
val cosmosClient = ClairveilCosmosClient(cosmosConfig, existingWalletSigner)
val wallet = cosmosClient.wallet(network, material, storage, proving)
val homeScreenReader: ClairveilWalletReader = wallet // No separate reader needed in this case.
```

`durableJournal.open` is your database adapter, not an SDK function: insert `record.operationId`, `payloadHash`, `action`, `expiresAtUnix` and `canRelay` before returning a `PrivacySubmissionObserver` bound to that row. If it throws, preparation returns no handle and unwinds its input reservation. An intent alone is not a signed or broadcast transaction. The observer-only storage constructor remains available for existing integrations that persist intent themselves.

`existingWalletSigner: CosmosClairveilSigner` delegates `address(prefix)`, `publicKey()` and `signDirect(signDocBytes)` to your wallet. Configure fee/denom/gas in [the Cosmos adapter](COSMOS_SDK_ADAPTER.md). For EVM use `ClairveilEvmClient(deployment, rpc, existingEvmSigner, reviewedV2Abi, queries).wallet(...)`; `EvmSigner` provides chain ID, address and signed transaction bytes. Reading against a compatible privacy query endpoint needs no ABI. A working V2 deployment and its actual ABI are required to write.

These names denote host-configured dependencies, not SDK-provided storage or a relayer server.
Network pins must come from authenticated operator configuration, independently of the queried node/prover.
For the pinned local development bundle, build `independentlyPinnedArtifacts` with `AuditVerifierArtifacts.load(manifestBytes, network.circuitIdentity, verificationKeysByCircuit, allowDevelopmentArtifacts = true)` and use `JvmClairveilCryptography.forDevelopmentOnly()`. The loader validates the exact manifest and all four verification keys. It currently accepts only **explicitly marked development bundles** with opt-in; a new URL does not turn this into a production setup.

`ClairveilStorage` requires a persistent index key of at least 32 bytes, kept separately from the encrypted DB.
The SDK derives the reservation owner from the wallet/network/pool namespace. Closing storage erases its owned
index factory's key copy, not host stores or managers already created from it. Material and stores are borrowed, not closed by a wallet.
Use an isolated note partition per wallet/network/pool; never adopt an unscoped inventory.
The [note store](../app/src/main/java/io/clairveil/sample/data/SqliteNoteStore.kt) and [reservation store](../app/src/main/java/io/clairveil/sample/data/SqliteReservationStore.kt) illustrate the required atomic updates. If the DB survives but its index key is missing, do **not** silently generate a new key and report its empty reservations as spendable; restore or reconcile first.

Persist signed-byte identity and expected transaction hash in
`beforeBroadcast`, then record acceptance in `accepted`. These callbacks must complete before the external call
or subsequent receipt handling. Do not use the low-level `untracked` observer in a production wallet.
Never journal note plaintext, audit/disclosure blindings, preparation objects or a full witness.

## 4. Choose One Operation

Refresh before planning a spend: preparation checks the known inputs again, but does not scan from the last cursor on your behalf. `expiresAtUnix` is an absolute Unix timestamp in **seconds**, for example `System.currentTimeMillis() / 1000 + 300`, not Android milliseconds.

```kotlin
val deposit = wallet.prepareDeposit(asset, amount, expiresAtUnix, memo = memo)
val transfer = wallet.prepareTransferStep(payment, expiresAtUnix, disclosure = disclosureOptions)
val batch = wallet.prepareBatchTransfer(payments, expiresAtUnix, disclosures = disclosureOptionsByPayment)
val withdrawal = wallet.prepareWithdrawStep(asset, amount, transparentRecipient, expiresAtUnix, relayed = true)
```

These are separate examples: do not prepare overlapping spends simultaneously merely to display alternatives.
Amounts use `BaseUnits` rather than formatted display strings; transfer recipients are `TransferRecipient(shieldedAddress, asset, amount, memo)`. Only withdrawals take a transparent destination. To deliberately operate on known notes only, `inventory(asset)` refreshes spent evidence **without** discovering new incoming payments. The old scalar `balance(asset)` is deprecated for this reason. For a screen use `refreshBalance` instead.
No transaction response creates a local note or inflates the balance. Only validated scan results add notes.

`synchronize` uses a fixed-height typed scan and atomic checkpoints, including partial-event recovery.
Continue explicitly while `hasMore` is true. Ordinary resume/reload does not require a genesis rescan.
Supply Room/SQLCipher or another store implementing the same atomic contract; the SDK does not choose a database.

## 5. Approve, Submit, Refresh

Preparation performs validation, input selection/path queries, reservation, audit/output construction, proving and
mandatory local Groth16 verification. Obtain privacy approval before preparation because a full witness can leave
the device for the explicitly trusted prover. Local verification does not undo that disclosure.

Show `action`, `details`, `expiresAtUnix`, actual payer/fee and `outputDisclosure(index)` / `hasSelfViewDisclosure(index)` for each payment in the approval UI. The low-level `proof` remains available but is not needed to render these fields.
`details.payments` supplies the actual output amounts/recipients (including helper/change outputs); these cannot be read
from the public transfer proof alone. Details are sensitive local approval metadata, not public journal data, and redact logging.

```kotlin
val anotherStep = wallet.prepareTransferStep(payment, expiresAtUnix).use { step ->
    if (!approve(step)) return@use false // Your UI; the SDK releases the unused reservation.
    val receipt = step.submit()
    showConfirmation(receipt.txHash) // Host UI
    step.requiresAnotherStep
}
val after = wallet.refreshBalance(asset)
// If anotherStep: finish syncing, then offer a new approval for the next step.
```

Leaving `use` without consuming the handle (including cancellation/exception) discards it. An already attempted submission or handoff is not undone or retried by `use`. Explicit `submit`, `handoff` and `discard` remain available for custom UI lifecycles. A process kill cannot run cleanup: reconcile the durable records on restart.

- `CREATE_ZERO_NOTE`: user-paid zero deposit needed by the 2x2 circuit.
- `MERGE_NOTES`: user-paid self-transfer consolidating notes.
- `PREPARE_WITHDRAW`: user-paid self-transfer creates the exact withdrawal note.
- `TRANSFER`, `BATCH_TRANSFER`, `WITHDRAW`, `DEPOSIT`: the corresponding transaction.

After a helper confirms, synchronize and prepare the next step explicitly. The SDK never silently loops,
automatically signs, or grants a relayer access to helpers. Batch is one 1..16-input / 1..32-output proof; it does not
silently fall back to multiple ordinary transfers. Change requires an available output slot.
Circuit-capacity/uint128 selection failure is an explicit replan, not partial execution.
When all 32 output slots are payments the wallet needs an exact input sum. It tries an exact note and
a bounded subset search, not an exhaustive search of the entire wallet. On failure leave a change slot
or prepare exact notes. A transfer or withdrawal that exceeds the available total is rejected before a paid helper.

## Relay and Recovery

Only a final withdrawal prepared with `relayed = true` has `canRelay = true`.
`handoff()` rechecks freshness/unspent state, records export and consumes local submit/discard authority.
The returned verified public effect retains the withdrawal recipient; a relayer supplies its own chain signer and fee.
The recipient needs no gas balance. Notes are not transferred to the relayer.

```kotlin
wallet.prepareWithdrawStep(asset, amount, recipient, expiresAtUnix, relayed = true).use { step ->
    if (!approve(step)) return@use
    if (step.canRelay) {
        relayClient.deliver(step.operationId, step.handoff()) // Authenticated host protocol.
    } else {
        step.submit() // User-paid helper. Confirm, refresh, then request the next approval.
    }
}
```

Export consumes the handle **before** network delivery. If delivery times out, check the same operation with the relayer and reconcile; do not prepare a new withdrawal or send the helper to the relayer.

A network relay protocol/authentication and server are host responsibilities. A public verified-proof object is not
an untrusted JSON import API. The receiving service independently validates its request/proof/runtime.
Do not deserialize arbitrary wire data as `VerifiedAuditProof`.

Every handle is one-shot. Approval rejection before broadcast, external acceptance and unknown outcomes are distinct.
Reservations remain blocked for ambiguous broadcasts/handoffs until durable records and chain evidence reconcile.
Restart does not resurrect a signing/proving authorization. A successful response alone does not mark notes spent.

## Adapter Differences

Cosmos configuration explicitly supplies chain ID, prefix, denom, fees and gas policy.
EVM additionally requires a trusted deployment, chain-aware signer and reviewed V2 ABI adapter.
Both execute the shared wallet lifecycle and verifier; no protocol planner is duplicated in the adapters.
Ordinary transparent balances, general signing, fee policy, approval UI, key backup and DApp permissions remain host-owned.

## Migration

This is a source/binary-breaking removal of earlier privacy APIs:
`ClairveilEvmWalletClient`, V1 submit/prover DTOs, legacy note/disclosure codecs, event/log scan fallbacks and independent
cursor setters are gone. Use `client.wallet(...)` and its explicit prepared transactions.
Use only the V2 note codec and version-3 stored row codec; note randomness has one canonical field rather than legacy
rho/blinding aliases. Scan audit epochs have one unsigned representation.

Preserve old DB partitions and unresolved journals for reconciliation. Do not rename V1 rows/cursors into V2,
delete unresolved reservations, reinterpret old ciphertext or advertise automatic fund migration.
Deploy a compatible V2 chain and use authenticated new network/artifact pins.
If migrating a previously custom V2 reservation manager, reconcile its owner/index-key namespace before adopting
the wallet's derived owner ID. Never treat an old owner's pending operations as an empty new reservation partition.

## Limits

The bundled public-data verifier is implemented and real-proof-tested. This does not implement a production
secure-memory backend, a mobile embedded prover, a relay service or a deployed EVM V2 ABI.
The explicit JVM secret backend is development-only. The [local Cosmos E2E harness](COSMOS_V2_LOCAL_E2E.md)
exercises real node/prover execution; see the validation report for remaining device/deployment gaps.
