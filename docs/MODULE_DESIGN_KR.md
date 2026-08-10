# Module Design (KR)

## Initial Publishing Shape

처음에는 하나의 published artifact로 시작합니다.

```text
io.clairveil:clairveil-android
```

이 방식은 초기 release, Maven Central 설정, 문서화, consumer onboarding을 단순하게 유지합니다.

Consumer는 아래 dependency를 설치합니다.

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
```

구체적인 consumer need가 생기기 전까지 첫 release line에서 BOM이나 별도 `core`/`cosmos`/`evm` artifact를
publish하지 않습니다.

## Internal Package Layout

하나의 artifact 안에 있더라도 내부 boundary는 별도 module처럼 엄격하게 유지합니다.

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.evm
io.clairveil.storage
io.clairveil.conformance
```

권장 source layout:

```text
src/main/java/io/clairveil/core
src/main/java/io/clairveil/prover
src/main/java/io/clairveil/cosmos
src/main/java/io/clairveil/evm
src/main/java/io/clairveil/storage
src/test/java/io/clairveil/conformance
```

Package name은 future extraction을 기계적으로 가능하게 해야 합니다.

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

EVM package는 Clairveil EVM privacy precompile ABI를 따르고, chain submission을 core privacy payload
construction과 분리합니다.

## Core Package

`io.clairveil.core`는 가능한 한 pure Kotlin이어야 합니다.

책임:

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

Core는 아래에 의존하면 안 됩니다.

- Retrofit, Ktor, or OkHttp concrete clients.
- Android UI.
- Cosmos SDK transaction signing.
- EVM JSON-RPC.
- ABI encoders that expose chain-specific function surfaces.
- Room.
- Android Keystore direct APIs.
- app analytics or logging.

## Storage Package

`io.clairveil.storage`는 mandatory database가 아니라 storage contract와 helper를 정의합니다.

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

허용:

- `StoredNote` model.
- note serializer/deserializer.
- scan result merge helper.
- spent-state helper.
- rollback/rescan helper.
- recovered note, nullifier status, spent marker, scan cursor를 함께 저장하는 atomic `commitScan` helper.

Room을 강제하지 않습니다. Production wallet은 자체 encrypted storage policy로 interface를 구현해야 합니다.
Room implementation은 필요하다면 optional integration test app에 둘 수 있습니다.
선택 method의 기본 구현은 fail-closed입니다. `privacy_scan` cursor나 nullifier status를 저장하지 못한
store가 stale local value를 spendable로 취급하면 안 되기 때문입니다.

## Prover Package

`io.clairveil.prover`는 external prover API를 감쌉니다.

책임:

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

Reference HTTP contract:

```text
POST /v1/prover/deposit        request v1, response v1
POST /v1/prover/transfer       request v2, response v2
POST /v1/prover/withdraw       request v2, response v2
POST /v1/proofs/batch-transfer request v1, response v1
```

`health()`와 `readiness()`는 v0.4 runtime route/circuit inventory를 파싱합니다. 모든 proof response는
strict versioned envelope를 사용하며 duplicate key, unknown field, trailing JSON, legacy shape를 거부합니다.
Deposit은 response/request/recomputed commitment 일치도 추가로 검증합니다. Deposit, transfer, withdraw는
lowercase canonical hex와 canonical 164-byte BN254 Groth16 framing을 요구하며, batch proof는 canonical
base64와 동결된 164-byte 길이를 요구합니다. Structured HTTP error는 status, error code, retryability를
보존하며 `429 busy`만 retryable입니다.

Default implementation은 platform HTTP transport를 사용하며 public API는 host app이 자체 transport를 주입할
수 있습니다. Remote prover request/response body는 privacy-sensitive합니다. 라이브러리는 이를 log하면 안 됩니다.

## Cosmos Package

`io.clairveil.cosmos`는 첫 번째 stable chain adapter입니다.

책임:

- Cosmos Clairveil LCD/gRPC-gateway queries.
- Cosmos privacy event parsing.
- `privacy_scan` v2 typed scan parsing, cursor persistence, validation-state persistence.
- Cosmos Merkle path query.
- Cosmos nullifier query와 batch `checkNullifiers` refresh.
- multi-input payload construction을 위한 `CommitmentPathsAtRoot` snapshot query.
- asset registry query.
- `MsgDeposit`, `MsgTransfer`, `MsgWithdraw` creation.
- `MsgBatchTransfer` creation.
- prepared/relayed withdraw payload submission using `MsgWithdraw`.
- Cosmos transaction signing or signed tx broadcast adapter.
- generated proto bindings for `clairveil.privacy.v1`.

`MsgWithdraw`에는 output note field가 없습니다. Cosmos package는 legacy `new_note_commitment`나
`encrypted_note` withdraw value를 만들면 안 됩니다.

## EVM Package

`io.clairveil.evm`은 EVM chain adapter입니다.

책임:

- EVM RPC interface.
- EVM signer interface.
- precompile ABI adapter interface.
- Clairveil EVM privacy precompile calldata and event helpers.
- precompile transaction input decoder for transfer disclosure inspection.
- Cosmos REST query reuse for tree, Merkle, nullifier, and event scanning.
- config model.
- `ClairveilEvmClient` high-level deposit, transfer, withdraw, relayed withdraw, and scan flows.
- feature-specific ABI support를 표현하는 precompile capability model.
- direct EOA와 native-denom precompile constraints를 adapter edge에 문서화.

Relayer policy, relay HTTP API, request authentication, rate limit, relayer key custody는 host app/backend
책임입니다. SDK는 production relay service가 아니라 canonical payload model과 submit helper를 제공해야 합니다.

## Conformance Package

`io.clairveil.conformance`는 fixture loader와 reusable test를 노출해야 합니다.

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

Single artifact release에서는 이 package를 처음에는 test-only source 또는 public test helper로 publish할 수
있습니다. Android output이 Go/JS fixture contract와 다르면 release build가 실패해야 합니다.

## Dependency Rules Inside One Artifact

모든 것이 하나의 artifact로 배포되므로 dependency discipline이 더 중요합니다.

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

SDK는 사용자가 모든 interface를 구현하도록 강제하면 안 됩니다.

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

EVM quick start는 Clairveil EVM precompile contract가 알려진 뒤 추가해야 합니다.

## Future Extraction Path

Single artifact가 너무 무거워지면 conceptual design을 깨지 않고 나중에 split합니다.

```text
io.clairveil:clairveil-core
io.clairveil:clairveil-prover-client
io.clairveil:clairveil-cosmos
io.clairveil:clairveil-evm
io.clairveil:clairveil-conformance-testkit
io.clairveil:clairveil-bom
```

Compatibility를 위해 umbrella artifact를 유지합니다.

```text
io.clairveil:clairveil-android
```

Umbrella artifact는 split artifact에 의존할 수 있으므로 초기 consumer가 즉시 migrate하지 않아도 됩니다.
