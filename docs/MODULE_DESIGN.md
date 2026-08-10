# Module Design

## Initial Publishing Shape

Start with one published artifact:

```text
io.clairveil:clairveil-android
```

This keeps early release, Maven Central setup, documentation, and consumer onboarding simple.

Consumers should install:

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
```

Do not publish a BOM or separate `core`/`cosmos`/`evm` artifacts in the first release line unless
there is a concrete consumer need.

## Internal Package Layout

Keep internal boundaries as strict as if they were separate modules:

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.evm
io.clairveil.storage
io.clairveil.conformance
```

Recommended source layout:

```text
src/main/java/io/clairveil/core
src/main/java/io/clairveil/prover
src/main/java/io/clairveil/cosmos
src/main/java/io/clairveil/evm
src/main/java/io/clairveil/storage
src/test/java/io/clairveil/conformance
```

The package names should make future extraction mechanical:

```text
io.clairveil.core          -> future clairveil-core
io.clairveil.prover        -> future clairveil-prover-client
io.clairveil.cosmos        -> future clairveil-cosmos
io.clairveil.evm   -> future clairveil-evm
io.clairveil.conformance   -> future clairveil-conformance-testkit
```

## Implementation Priority

```text
Core SDK:
  io.clairveil.core
  io.clairveil.prover
  io.clairveil.cosmos
  io.clairveil.storage
  io.clairveil.conformance

Clairveil EVM:
  io.clairveil.evm
```

The EVM package follows the Clairveil EVM privacy precompile ABI and keeps chain submission separate from
core privacy payload construction.

## Core Package

`io.clairveil.core` should be pure Kotlin where possible.

Responsibilities:

- root signing message model.
- privacy material derivation.
- spend/view/disclosure keys.
- shielded address encode/decode.
- note creation.
- note commitment.
- note encryption/decryption.
- nullifier calculation.
- transfer and withdraw payload construction.
- prepared withdraw payload construction for relayed withdraw.
- selective disclosure payload encode/decode.
- planner for transfer and withdraw note selection.
- normalized event decryption.
- stable error codes.
- runtime schema validation for payloads, events, notes, and prover responses.

Core must not depend on:

- Retrofit, Ktor, or OkHttp concrete clients.
- Android UI.
- Cosmos SDK transaction signing.
- EVM JSON-RPC.
- ABI encoders that expose chain-specific function surfaces.
- Room.
- Android Keystore direct APIs.
- app analytics or logging.

## Storage Package

`io.clairveil.storage` should define storage contracts and helpers, not a mandatory database.

```kotlin
interface ClairveilNoteStore {
    suspend fun upsert(notes: List<StoredNote>)
    suspend fun markSpent(nullifiers: List<Bytes32>)
    suspend fun setNullifierStatuses(statuses: List<NullifierStatus>)
    suspend fun listTracked(assetId: AssetId? = null): List<StoredNote>
    suspend fun listSpendable(assetId: AssetId): List<StoredNote>
    suspend fun getCursor(chainId: String): ScanCursor?
    suspend fun setCursor(chainId: String, cursor: ScanCursor)
    suspend fun getPrivacyScanCursor(chainId: String): PrivacyScanCursorV1?
    suspend fun setPrivacyScanCursor(chainId: String, cursor: PrivacyScanCursorV1)
    suspend fun getPrivacyScanValidationState(chainId: String): PrivacyScanValidationStateSnapshotV2?
    suspend fun setPrivacyScanValidationState(chainId: String, state: PrivacyScanValidationStateSnapshotV2)
    suspend fun commitScan(update: ClairveilNoteStoreScanCommit)
    suspend fun rollbackTo(heightOrBlock: Long)
}
```

Allowed here:

- `StoredNote` model.
- note serializer/deserializer.
- scan result merge helper.
- spent-state helper.
- rollback/rescan helper.
- atomic `commitScan` helper that persists recovered notes, nullifier statuses, spent markers, and
  scan cursors together.

Do not force Room. Production wallets should implement the interface using their own encrypted
storage policy. A Room implementation can live in an optional integration test app if needed.
The default optional methods fail closed because a stale local note store must not mark notes
spendable when `privacy_scan` cursors or nullifier statuses cannot be persisted.

## Prover Package

`io.clairveil.prover` wraps the external prover API.

Responsibilities:

- transfer proof request.
- withdraw proof request.
- proof response parsing and validation.
- timeout, cancellation, auth header, malformed response, and payload-hash validation.

Public interface:

```kotlin
interface ClairveilProverClient {
    suspend fun health(): ClairveilProverRuntimeStatus
    suspend fun readiness(): ClairveilProverRuntimeStatus
    suspend fun proveDeposit(request: DepositProverRequest): DepositProof
    suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
    suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof
}
```

The reference HTTP contract is:

```text
POST /v1/prover/deposit        request v1, response v1
POST /v1/prover/transfer       request v2, response v2
POST /v1/prover/withdraw       request v2, response v2
POST /v1/proofs/batch-transfer request v1, response v1
```

`health()` and `readiness()` parse the v0.4 runtime route/circuit inventory. All proof responses use
strict versioned envelopes and reject duplicate keys, unknown fields, trailing JSON, and legacy shapes.
Deposit additionally requires response/request/recomputed commitment equality. Deposit, transfer, and
withdraw require lowercase canonical hex and canonical 164-byte BN254 Groth16 framing; batch proof bytes
use canonical base64 and the frozen 164-byte length. Structured HTTP errors preserve status, error code,
and retryability; only `429 busy` is retryable.

The default implementation uses the platform HTTP transport, while the public API allows host apps to
inject their own transport. Remote prover request and response bodies are privacy-sensitive. The library
must not log them.

## Cosmos Package

`io.clairveil.cosmos` is the first stable chain adapter.

Responsibilities:

- Cosmos Clairveil LCD/gRPC-gateway queries.
- Cosmos privacy event parsing.
- `privacy_scan` v2 typed scan parsing, cursor persistence, and validation-state persistence.
- Cosmos Merkle path query.
- Cosmos nullifier query and batch `checkNullifiers` refresh.
- `CommitmentPathsAtRoot` snapshot query for multi-input payload construction.
- asset registry query.
- `MsgDeposit`, `MsgTransfer`, `MsgWithdraw` creation.
- `MsgBatchTransfer` creation.
- prepared/relayed withdraw payload submission using `MsgWithdraw`.
- Cosmos transaction signing or signed tx broadcast adapter.
- generated proto bindings for `clairveil.privacy.v1`.

`MsgWithdraw` has no output note fields. The Cosmos package must not create legacy
`new_note_commitment` or `encrypted_note` withdraw values.

## EVM Package

`io.clairveil.evm` is the EVM chain adapter.

Responsibilities:

- EVM RPC interface.
- EVM signer interface.
- precompile ABI adapter interface.
- Clairveil EVM privacy precompile calldata and event helpers.
- precompile transaction input decoder for transfer disclosure inspection.
- Cosmos REST query reuse for tree, Merkle, nullifier, and event scanning.
- config model.
- `ClairveilEvmClient` high-level deposit, transfer, withdraw, relayed withdraw, and scan flows.
- precompile capability model for feature-specific ABI support.
- direct EOA and native-denom precompile constraints documented at the adapter edge.

Relayer policy, relay HTTP APIs, request authentication, rate limits, and relayer key custody are
host app/backend responsibilities. The SDK should expose canonical payload models and submit
helpers, not a production relay service.

## Conformance Package

`io.clairveil.conformance` should expose fixture loaders and reusable tests for:

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

In a single artifact release, this package can initially be test-only source or published public
test helpers. Release builds should fail if Android output diverges from the Go/JS fixture contract.

## Dependency Rules Inside One Artifact

Because everything ships in one artifact, dependency discipline matters more.

Good:

```text
core models are independent.
cosmos imports core.
prover imports core.
evm imports core.
storage imports core.
core imports none of cosmos/prover/evm/storage concrete implementations.
```

Avoid:

```text
core importing cosmos REST DTOs.
core importing EVM ABI types.
core importing OkHttp/Retrofit/Ktor.
core importing Room entities.
public API exposing concrete transport libraries.
```

## Quick Start Versus Advanced Injection

The SDK should not force users to implement every interface.

Quick start:

```kotlin
val client = ClairveilCosmosClient.create(
    config = ClairveilCosmosConfig(...),
    signer = signer,
)
```

Advanced:

```kotlin
val client = ClairveilCosmosClient(
    config = config,
    api = customApi,
    signer = customSigner,
    prover = customProver,
    noteStore = customNoteStore,
)
```

EVM quick start should be added only after Clairveil EVM precompile contract is known.

## Future Extraction Path

If the single artifact becomes too heavy, split later without breaking the conceptual design:

```text
io.clairveil:clairveil-core
io.clairveil:clairveil-prover-client
io.clairveil:clairveil-cosmos
io.clairveil:clairveil-evm
io.clairveil:clairveil-conformance-testkit
io.clairveil:clairveil-bom
```

Keep an umbrella artifact for compatibility:

```text
io.clairveil:clairveil-android
```

The umbrella artifact can depend on the split artifacts so early consumers do not have to migrate
immediately.
