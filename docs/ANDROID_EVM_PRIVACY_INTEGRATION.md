# Android EVM Privacy Integration Guide

Korean version: [ANDROID_EVM_PRIVACY_INTEGRATION_KR.md](ANDROID_EVM_PRIVACY_INTEGRATION_KR.md)

This guide explains how `clairveil-android` is structured and how a host Android app should
integrate Clairveil privacy features on an EVM precompile chain.

The SDK is distributed as a single Android artifact:

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
```

## 1. Overview

Clairveil privacy is not implemented entirely inside the Android app. The full system includes the
Android SDK, an EVM precompile, Cosmos REST/gRPC Gateway queries, a ZK prover, and chain-side
privacy module state.

```text
Android app
  - owns wallet/private key material
  - signs EVM transactions
  - configures endpoints and prover URL
  - owns UI state, note cache, and balance display
        |
        v
clairveil-android AAR
  - creates and decrypts notes
  - computes commitments and nullifiers
  - scans notes
  - plans transfer/withdraw operations
  - prepares relayed-withdraw payloads
  - builds prover requests
  - builds EVM precompile ABI calldata
  - verifies transaction receipts
        |
        +---- EVM RPC ----> EVM privacy precompile
        |                    - deposit
        |                    - transfer
        |                    - withdraw
        |
        +---- REST -------> /clairveil/privacy/v1/*
        |                    - tree_state
        |                    - events
        |                    - nullifier
        |                    - merkle_path
        |                    - audit_config
        |
        +---- HTTP -------> clairveil-proverd
                             - transfer proof
                             - withdraw proof
```

On an EVM-facing chain, the Android app sends a normal Ethereum transaction. The transaction `to`
address is the privacy precompile address, and the node-side precompile executes the chain's
privacy keeper logic.

## 2. Package Responsibilities

### `io.clairveil.core`

Chain-agnostic privacy primitives and workflow logic.

Key files:

- `ClairveilCore.kt`
- `PrivacyMaterial.kt`
- `Notes.kt`
- `Payloads.kt`
- `Planning.kt`
- `Events.kt`

Responsibilities:

- derive spend/view/disclosure keys from a root seed
- generate shielded addresses
- create notes
- compute note commitments
- compute note nullifiers
- encrypt/decrypt deposit and transfer notes
- build transfer/withdraw payloads
- plan note selection and operation steps

Important concepts:

- **Note**: a fragment of shielded balance. The user's shielded balance is the sum of spendable notes.
- **Commitment**: the value inserted into the chain-side Merkle tree for a note.
- **Nullifier**: the chain-visible value proving that a note was spent. A nullifier can be used once.
- **Merkle path**: the witness proving that a note commitment belongs to the current tree.

### `io.clairveil.evm`

Client layer for EVM precompile chains. Chains that expose privacy operations through EVM
transactions use this package.

Key files:

- `ClairveilEvmWalletClient.kt`
- `ClairveilEvmClient.kt`
- `ClairveilEvmPrecompileAbi.kt`
- `ClairveilEvmPrecompileAbiAdapter.kt`
- `EvmAbi.kt`
- `JavaNetEvmRpcClient.kt`
- `EvmPrivacyEventScanner.kt`
- `ClairveilEvmReceiptVerifier.kt`
- `ClairveilEvmSession.kt`

The recommended entry point is `ClairveilEvmWalletClient`.

```kotlin
val client = ClairveilEvmWalletClient(
    config = ClairveilEvmWalletConfig(evm = evmConfig),
    rpc = JavaNetEvmRpcClient(evmConfig.rpcUrl),
    signer = appEvmSigner,
    prover = HttpClairveilProverClient(proverEndpoint),
    api = HttpClairveilCosmosApi(evmConfig.toCosmosQueryConfig()),
)
```

`ClairveilEvmClient` is the lower-level chain client. It owns submission, receipt verification, and
event scanning behavior used by `ClairveilEvmWalletClient`.

### `io.clairveil.cosmos`

REST query adapter. Even in the EVM precompile path, tree/nullifier/Merkle/event reads come from the
Cosmos REST/gRPC Gateway surface.

Key files:

- `CosmosApi.kt`
- `CosmosModels.kt`
- `CosmosAmountParser.kt`

Required REST surface:

```text
GET /clairveil/privacy/v1/tree_state
GET /clairveil/privacy/v1/audit_config
POST /clairveil/privacy/v1/privacy_scan
POST /clairveil/privacy/v1/nullifiers
GET /clairveil/privacy/v1/merkle_path/{commitment}
GET /clairveil/privacy/v1/commitment/{commitment}
POST /clairveil/privacy/v1/commitment_paths_at_root
```

Legacy event/nullifier routes are fallback-only. Typed scan pages, validation state, and cursors must
be committed atomically, and failed nullifier checks must leave notes unspendable.

### `io.clairveil.prover`

HTTP client for the external ZK proof server.

Key files:

- `HttpClairveilProverClient.kt`
- `ProverJson.kt`
- `ClairveilProverContracts.kt`

Used endpoints:

```text
GET /healthz
GET /readyz
POST /v1/prover/deposit
POST /v1/prover/transfer
POST /v1/prover/withdraw
POST /v1/proofs/batch-transfer
```

All state-changing privacy flows require the matching proof. The v0.4 deposit response is accepted
only when its JSON shape is exact, its commitment matches the recomputed NoteV1 commitment, and its
164-byte BN254 frame is canonical. `health()` and `readiness()` expose the runtime route/circuit
inventory so apps can fail before sending a witness to an unavailable route.

### `io.clairveil.storage`

Note-store interfaces and an in-memory implementation. Production apps may use this shape to store
notes in their own encrypted storage.

Important rule:

```text
Do not calculate shielded balance from local cache alone.
Spent state must be refreshed through scan results and nullifier-used queries.
```

## 3. EVM Precompile ABI

Default privacy precompile address:

```text
0x100000000000000000000000000000000000000b
```

ABI:

```text
deposit((bytes,bytes,bytes))
transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64))
transferWithAuthorization((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))
withdraw((bytes,bytes,bytes,string,address,string,uint64))
withdrawWithAuthorization((bytes,bytes,bytes,string,address,string,uint64),(address,address,uint256,uint64,uint8,bytes))
batchTransfer(bytes32,(bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64)[])
batchTransferWithAuthorization(bytes32,((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))[])
singleProofBatchTransfer((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64))
singleProofBatchTransferWithAuthorization((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))
```

The ABI is defined by `ClairveilEvmPrecompileAbi` and `ClairveilEvmPrecompileAbiAdapter`.
For relayer-payer flows, use the `*WithAuthorization` adapter methods so the submitted EVM
transaction payer can be the relayer while the privacy action remains bound to the authorized
effective sender.

### Deposit Calldata

Deposit moves transparent balance into the shielded pool and appends a new note commitment to the
tree.

Inputs:

- note commitment
- encrypted note
- deposit proof bytes

Flow:

```text
user enters amount
-> SDK creates note
-> SDK builds commitment and encrypted note
-> SDK requests POST /v1/prover/deposit
-> SDK builds payable deposit ABI calldata
-> app signer signs EVM tx
-> eth_sendRawTransaction
-> precompile executes privacy deposit
-> commitment is appended to the tree
-> scan recovers the note and updates shielded balance
```

The SDK must not increase local shielded balance only because deposit broadcast succeeded. Shielded
balance changes only after scan recovers the note from chain events.

Deposit amount is carried by EVM transaction value. The calldata does not include an amount string;
the proof binds the amount, denom-derived asset ID, and note commitment.

### Transfer Calldata

Transfer sends shielded value to another shielded address or reorganizes the user's own notes through
self-transfer/merge.

Inputs:

- proof bytes
- Merkle root
- input nullifiers
- output commitments
- output encrypted notes
- user disclosure fields
- audit disclosure fields

Current circuit shape:

```text
inputs: 2
outputs: 2
```

Because of this shape, even a simple single-note transfer may require a zero helper note or a
self-merge step.

### Batch Transfer Calldata

`ClairveilEvmClient.batchTransfer` implements the high-level single-proof 16-input/32-output
Clairveil flow. It selects verified-unspent notes, refreshes every input path at the same current
root, reserves all inputs, requests one batch proof, and calls `singleProofBatchTransfer`.

`submitDirectBatchTransfer` is a separate low-level API for `batchTransfer(bytes32, request[])`.
Every item is an already prepared two-input/two-output transfer with its own proof and root. Do not
use direct batch as a substitute for the single-proof planner.

### Withdraw Calldata

Withdraw moves shielded value back to a transparent EVM address.

Inputs:

- proof bytes
- Merkle root
- input nullifier
- amount string
- recipient EVM address
- chain id
- expires_at_unix

Important constraint:

```text
withdraw requires an exact-match note.
```

For example, withdrawing 10 requires a spendable note with amount 10. If no exact note exists, the
SDK auto planner first creates the exact note through self-transfer, then performs withdraw.

## 4. Operation Flow

### Account/session

The app obtains the transparent EVM address and public key from its wallet. The SDK then creates a
root signing message, the app signer signs that message, and the SDK derives privacy material and a
shielded address from the root signature.

Host app usage:

```kotlin
val account = client.deriveAccount(
    transparentPublicKey = publicKey,
    transparentAddress = evmAddress,
)
```

### Deposit

```kotlin
val result = client.deposit(
    account = session.account,
    amount = BaseUnits.of(...),
    memo = "privacy deposit",
)
```

SDK responsibilities:

- transparent balance precheck
- note creation
- commitment/encrypted-note creation
- canonical deposit proof request and response validation
- deposit calldata creation
- transaction broadcast
- receipt verification for the expected `PrivacyDeposit` event

Host app responsibilities:

- collect amount input
- sign EVM transaction with the wallet key
- display transaction result
- trigger or expose scan after deposit

### Scan

```kotlin
val scan = client.scanNotes(
    account = session.account,
    request = ClairveilEvmScanRequest(fromBlock = 0, blockLimit = 9_999),
)
```

SDK scan flow:

```text
REST events query
-> EVM logs fallback
-> REST tx search fallback
-> encrypted note decrypt
-> recover only notes owned by the account
-> compute each note nullifier
-> query /nullifier/{id}
-> finalize isSpent
```

Chain state is the source of truth for spent notes. Client-side `isSpent` is a local representation
used for UX and planner input filtering.

### Transfer

```kotlin
val result = client.transfer(
    account = session.account,
    recipient = shieldedRecipient,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)
```

SDK responsibilities:

- nullifier preflight to avoid stale notes
- spendable note selection
- zero helper deposit when required
- self-merge when required
- transfer payload creation
- transfer proof request
- transfer calldata creation
- broadcast each transaction
- apply spent nullifiers
- rescan and merge notes

Host app responsibilities:

- collect recipient shielded address
- pass fresh scanned notes
- display auto-plan steps
- sign each on-chain transaction

User disclosure is optional. The default is all-private user disclosure, while audit disclosure is
still built from `audit_config` because the chain requires it.

```kotlin
val publicDisclosure = TransferDisclosureOptions.publicDisclosure(
    TransferDisclosurePolicy.AMOUNT_TO,
)

val recipientEncryptedDisclosure = TransferDisclosureOptions.recipientEncrypted(
    policy = TransferDisclosurePolicy.AMOUNT_FROM,
    targetPubKey = recipientDisclosurePubKey,
)
```

Pass the option to transfer calls:

```kotlin
client.transfer(
    account = session.account,
    recipient = shieldedRecipient,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
    userDisclosureOptions = publicDisclosure,
)
```

Supported policies map to the current Clairveil wire values: `ALL_PRIVATE`,
`AMOUNT`, `TO`, `AMOUNT_TO`, `FROM`, `AMOUNT_FROM`, `FROM_TO`, and `AMOUNT_FROM_TO`.
Supported user disclosure modes are `NONE`, `PUBLIC`, and `RECIPIENT_ENCRYPTED`. Planner helper
transactions such as zero-note preparation and self-merge stay all-private; the requested user
disclosure is applied only to the final user-facing transfer.

### Decode Transfer Disclosure

Apps that need to inspect a transfer disclosure from transaction history should read the EVM
transaction input, decode the Clairveil precompile call, then decode the user disclosure payload.

```kotlin
val input = evmRpc.getTransactionInput(txHash)
    ?: error("Transaction input not found")
val call = ClairveilEvmPrivacyCallDecoder.decode(input)
val transfer = call as? ClairveilEvmPrivacyCall.Transfer
    ?: error("Not a Clairveil transfer")

val decoded = ClairveilCore().decodeUserDisclosure(
    policy = transfer.userPrivacyPolicy,
    mode = transfer.userDisclosureMode,
    preparedDisclosure = transfer.preparedUserDisclosure,
    disclosureKey = account.material.disclosureKey,
)
```

`PUBLIC` disclosure returns plaintext directly and does not require a key. `RECIPIENT_ENCRYPTED`
requires the recipient's `PrivacyMaterial.disclosureKey`. Apps may expose
`PrivacyMaterial.disclosurePublicKey?.compressed` as the recipient disclosure public key for
encrypted disclosure targets.

The SDK decodes user disclosure. Audit disclosure is encoded from chain `audit_config` for the
chain/auditor flow; the audit private key is not an Android wallet secret and is not managed by the
SDK.

### Withdraw

```kotlin
val result = client.withdraw(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)
```

SDK responsibilities:

- nullifier preflight to avoid stale notes
- find an exact-match note
- create an exact note through self-transfer when needed
- withdraw payload creation
- withdraw proof request
- withdraw calldata creation
- transaction broadcast
- receipt verification for the expected `PrivacyWithdraw` event
- apply spent nullifier

Host app responsibilities:

- collect transparent recipient
- pass fresh scanned notes
- display auto-plan steps
- sign each on-chain transaction

### Relayed Withdraw

Relayed withdraw splits preparation and submission. The shielded note owner prepares a final
withdraw payload, and a relayer submits the same withdraw call with its own transparent EVM signer.

```kotlin
val prepared = client.prepareWithdrawForRelay(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)

val tx = relayerClient.submitPreparedWithdrawAsRelayer(
    payload = prepared.preparedPayload,
    chainNowUnix = latestChainBlockTimeUnix,
)
```

SDK responsibilities:

- find or create the exact withdraw note
- build the withdraw payload from the user's privacy material
- request the withdraw proof
- create a canonical `PreparedWithdrawPayload`
- validate `payload_hash`, `chain_id`, denom, recipient prefix, and expiration before submit
- ABI-encode the relayer-submitted withdraw call

Host app or relayer service responsibilities:

- decide how the prepared payload is handed to the relayer
- fetch latest chain block time and pass it as `chainNowUnix` immediately before relay submit
- authenticate, rate limit, and policy-check relay requests
- keep the relayer private key outside the user wallet
- pay gas with the relayer account
- display that the transparent recipient is the payload recipient, not the relayer

The SDK does not include a production relay HTTP server. A local/dev app may use an injected
`ClairveilEvmWalletClient` with a relayer signer, but production should normally use a backend
relayer service that validates the prepared payload and then calls `submitPreparedWithdrawAsRelayer`.

### Auto-plan and Manual Signing

`ClairveilEvmAutoPlanOptions` controls whether the SDK may create helper transactions before the
final transfer or withdraw.

```kotlin
ClairveilEvmAutoPlanOptions(
    enabled = true,
    autoDummy = true,
    autoSign = true,
)
```

When `autoSign=true`, high-level calls such as `transfer`, `withdraw`, and
`prepareWithdrawForRelay` may submit every required planner step automatically.

When `autoSign=false`, high-level calls intentionally fail fast. The host app should call exactly
one step at a time:

```kotlin
val progress = client.executeWithdrawPlanStep(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
    autoPlanOptions = ClairveilEvmAutoPlanOptions(
        enabled = true,
        autoDummy = true,
        autoSign = false,
    ),
)
```

The SDK decides the next protocol step and returns `ClairveilEvmAutoPlanProgress`. The host app
owns the UX: dialogs, "Sign next step" buttons, cancellation, retry, and status messages.

## 5. Host App Responsibilities

### Signer

The SDK does not own private keys. The host app must implement `EvmSigner`.

```kotlin
interface EvmSigner {
    suspend fun address(): String
    suspend fun signTransaction(call: EvmCall): ByteArray
    suspend fun signRootMessage(message: ByteArray): ByteArray
}
```

Every on-chain transaction must be signed separately.

```text
deposit tx sign
transfer tx sign
self-merge tx sign
zero helper deposit tx sign
withdraw tx sign
```

Before signing an EVM transaction, nonce, gas limit, fee data, recipient, value, and calldata must be
final. Gas limit is part of the signed transaction and cannot be changed after signing. The host app
should adapt its existing wallet/signing stack to the `EvmSigner` interface.

### Endpoint Configuration

The app must configure these values per chain:

```text
EVM RPC URL
REST URL
Prover URL
Cosmos chain id
EVM chain id
account prefix
shielded address prefix
denom
decimals
precompile address
gas policy
```

Recommended runtime endpoint fields:

```text
EVM RPC: <evm-rpc-url>
REST:    <privacy-rest-url>
Prover:  <prover-url>
```

When testing a local node from a physical device, use a device-visible URL. Do not hard-code
`adb reverse`, private IP, or local port mappings into SDK documentation or SDK behavior.

### Note State

The app may keep `recoveredNotes` in UI state or persistent storage. Before transfer/withdraw, pass
notes that were refreshed by scan or by nullifier preflight.

Recommended production storage behavior:

- encrypted storage backed by Android Keystore
- separate keys by chain id, account, and shielded address
- invalidate cache when endpoint/chain identity changes
- support rescanning from block 0 or from the deployment block

### Balance Display

Transparent balance display may fall back from EVM RPC to bank REST when the RPC balance query is
unavailable. Deposit preflight is stricter: the SDK only trusts the EVM RPC balance as the spendable
native balance for an EVM precompile transaction. Shielded balance is the sum of spendable notes.
For `ClairveilEvmRecoveredNote`, a note is spendable only when `isSpent=false` and
`nullifierStatus=VERIFIED_UNSPENT`. Unknown nullifier status is not spendable.

```text
shielded balance = sum(notes recovered by scan where isSpent=false and nullifierStatus=VERIFIED_UNSPENT)
```

Do not increase shielded balance from local deposit success alone.

## 6. Local Test Environment

The local test environment exists only to verify the SDK's external dependencies. The SDK docs must
not pin any developer-specific address, port, or working directory.

Required components:

- an EVM-compatible chain node with privacy support
- `/clairveil/privacy/v1/*` REST/gRPC Gateway
- `clairveil-proverd` compatible with the chain and circuit artifacts
- ZK artifact directory used by the prover

The local test runner should inject these values into the test app or integration test:

```text
evmRpcUrl=<evm-rpc-url>
privacyRestUrl=<privacy-rest-url>
proverUrl=<prover-url>
privacyChainId=<chain-id>
nativeDenom=<denom>
```

## 7. Testnet/Mainnet Checklist

When privacy is deployed on a public testnet or mainnet, the host app should only need endpoint and
chain configuration changes. The following requirements must still be satisfied.

### Chain side

- Privacy precompile is deployed.
- Precompile address matches SDK config.
- The chain includes the privacy module.
- REST/gRPC Gateway exposes `/clairveil/privacy/v1/*`.
- `audit_config` contains the audit public key required for prover/disclosure.
- Merkle tree state and Merkle path queries work.
- Nullifier query works.
- Deposit/transfer/withdraw events are indexed.
- State-changing precompile transactions are sent from a direct EOA. The current configured
  precompile rejects forwarding contracts and EIP-7702 delegated EOA code.
- The configured SDK denom matches the chain's native privacy coin denom. Deposit and withdraw
  amounts are native-denom coin strings. The public Maroo testnet RPC validated in August 2026 uses
  `atokrw`; local Maroo smoke chains may use `aokrw`.
- EVM `evmChainId` and Clairveil privacy `chainId` are configured separately. The same Maroo testnet
  smoke reported EVM `450815` and privacy payload `maroo-testnet-1`.

### Prover side

- A compatible `clairveil-proverd` is running for the target chain/circuits.
- Transfer and withdraw artifacts are both available.
- Android clients can reach the prover URL.
- Production deployments define auth, rate limits, timeouts, and payload-size limits.

### Android app side

- Use the target EVM RPC URL.
- Use the target privacy REST URL.
- Use the target prover URL.
- Match `chainId`, `evmChainId`, `denom`, `decimals`, `accountPrefix`, and `shieldedPrefix`.
- Verify that the account root signing message matches the target chain/account model.
- Separate or invalidate caches when chain id changes.
- Allow scan from deployment block or from block 0.

## 8. Gas and Fee Policy

The SDK does not choose a chain-wide or operation-wide gas limit. `EvmCall.gasLimit` is nullable, and
SDK-generated precompile calls leave it null unless the caller explicitly supplies one. The host app's
signer should estimate gas per transaction and then sign the finalized EVM transaction.

Recommended production flow:

```text
build payload/proof
-> build ABI calldata
-> eth_estimateGas
-> apply buffer, e.g. estimate * 1.2
-> fetch fee data
-> finalize nonce/gas/fee
-> sign EVM tx
-> broadcast
```

Fee data depends on the chain:

- Legacy chain: `eth_gasPrice`
- EIP-1559 chain: `eth_feeHistory`, `eth_maxPriorityFeePerGas`, latest block base fee

Important:

```text
Even when gas fee is zero, gasLimit must still be sufficient.
If gasLimit is too low, the transaction fails out-of-gas.
```

## 9. Security and Operations

### Private key

The SDK does not manage private keys. The host app keeps private keys in its existing wallet stack
and provides only an `EvmSigner` implementation to the SDK.

### Prover payload

Transfer/withdraw proof generation sends witness-like note data to the prover. Production remote
prover deployments must define payload sensitivity, TLS, auth, and logging policies.

### Note cache

The note cache is a convenience layer. The final source of truth is chain events plus the nullifier
set. After app restart, scan/nullifier queries must refresh spent state.

### Endpoint mismatch

Testing across local, testnet, and mainnet can easily create stale notes. When chain identity or
endpoint changes, rescan notes and clear cache when needed.

## 10. Troubleshooting

### Scan shows `spent=false` for an already spent note

Possible causes:

- withdraw event was not scanned
- `/nullifier/{id}` REST query is unavailable
- the app is showing cache from another endpoint
- scan range does not include the transaction block

The SDK queries each recovered note nullifier after scan. If spent state is still wrong, check the
REST endpoint and scan range first.

### EVM transaction reverted

Possible causes:

- nullifier already used
- Merkle root/path mismatch
- proof mismatch
- recipient, amount, or chain id mismatch
- out-of-gas

Out-of-gas often appears as a receipt where `gasUsed` exactly equals the transaction `gas`, while
the same calldata succeeds through `eth_call`.

Some EVM-compatible chains surface native precompile failures only in chain-specific transaction logs
rather than standard EVM revert data. `JavaNetEvmRpcClient` accepts an optional
`EvmTransactionFailureResolver` so the host app can attach richer diagnostics from its chain adapter
while the SDK remains chain-neutral.

### Withdraw sends transfer first

This can be normal. Withdraw requires an exact-match note. The SDK auto planner may send a
self-transfer first to create a note with the exact withdraw amount.

### Shielded balance does not increase immediately after deposit

This is normal. Deposit is a transparent-to-shielded-pool transaction. Shielded balance should
increase only after scan recovers the note from chain events.

## 11. Core Rules

```text
1. The host app owns private keys and EVM transaction signing.
2. The SDK owns privacy notes, payloads, prover requests, and precompile calldata.
3. The chain is the final source of truth for the commitment tree and nullifier set.
4. Shielded balance is confirmed only through scan.
5. Transfer/withdraw require a proof server.
6. Withdraw may require an internal self-transfer because it needs an exact-match note.
7. Every on-chain transaction requires a separate signature.
8. Relayed withdraw is prepared by the user client and submitted by the relayer signer.
9. Relayer support requires a product/backend contract; the SDK supplies payload and submit helpers.
10. Gas limit should be based on per-transaction estimation.
11. Endpoint, chain id, denom, and cache must be separated across local/testnet/mainnet.
12. Configured EVM privacy precompile calls require a direct EOA signer unless the chain explicitly supports another sender model.
```
