# Architecture (KR)

## 목표

`clairveil-android`는 먼저 Clairveil privacy 기능을 하나의 Android/Kotlin 라이브러리로 제공해야 하며,
앱이 특정 chain surface에 고정되지 않도록 설계합니다.

동일한 privacy workflow는 아래 두 경로를 모두 지원해야 합니다.

- 현재 로컬 Clairveil prototype에서 사용하는 Cosmos SDK module 접근.
- 사용자가 EVM surface를 통해 접근하는 Clairveil EVM용 EVM precompile 접근.

현재 target은 Clairveil reference Cosmos contract와 Clairveil EVM privacy precompile ABI를 모두 포함합니다.

초기 Maven artifact:

```text
io.clairveil:clairveil-android
```

내부 package boundary는 엄격하게 유지합니다.

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.evm
io.clairveil.storage
io.clairveil.conformance
```

## 핵심 원칙

시스템을 두 레이어로 분리합니다.

```text
Privacy core:
  key derivation
  shielded account
  note creation
  note scan/decryption
  commitment/nullifier
  proof payload
  disclosure
  note selection planner
  stable errors and schema validation
  note serialization and merge helpers

Chain client:
  query tree state
  query Merkle path
  query nullifier status
  scan chain events/logs
  submit deposit/transfer/withdraw
```

Core layer는 최종 transaction이 Cosmos `MsgTransfer`인지 EVM precompile call인지 알면 안 됩니다.
정규화된 event를 복호화할 수는 있지만, Cosmos REST page나 EVM log를 직접 가져오면 안 됩니다.

## Package Scope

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

EVM package는 Clairveil EVM privacy transaction을 ABI calldata로 제출하고, tree, Merkle path,
nullifier, event scan에는 Cosmos REST query surface를 재사용합니다.

## High Level Flow

```text
Wallet
  -> derive privacy material
  -> scan/decrypt notes
  -> choose note inputs
  -> build prover payload
  -> request proof
  -> build chain-specific submit call
  -> sign and broadcast
```

Cosmos:

```text
proof + payload
  -> MsgDeposit / MsgTransfer / MsgWithdraw
  -> Cosmos TxRaw
  -> REST/gRPC broadcast
```

EVM:

```text
proof + payload
  -> current Clairveil-compatible privacy precompile ABI calldata
  -> tx.to = privacy precompile
  -> EVM signed transaction
  -> eth_sendRawTransaction
```

## Event Scan Model

현재 Clairveil/Cosmos note sync는 typed REST/gRPC-gateway query를 우선 사용합니다.

```text
POST /clairveil/privacy/v1/privacy_scan
```

SDK는 full typed cursor와 cross-page validation state를 recovered note/nullifier status와 atomic하게
저장합니다. Legacy event page는 typed scan이 unavailable일 때만 사용합니다.

Clairveil EVM은 같은 typed projection을 사용하거나 precompile을 아래 경로로 scan할 수 있습니다.

```text
eth_getLogs
or
Blockscout or a custom indexer
```

Compact event만으로는 encrypted note/nullifier 전체를 얻을 수 없으므로 current scanner는 EVM transaction
calldata도 함께 복구합니다.

## Recommended Runtime Shape

```kotlin
class ClairveilService(
    private val core: ClairveilCore,
    private val chain: ClairveilChainGateway,
    private val prover: ClairveilProverClient,
    private val signer: ClairveilSigner,
    private val noteStore: ClairveilNoteStore,
)
```

앱은 high-level method를 호출하는 형태가 좋습니다.

```kotlin
deriveAccount()
scanNotes()
deposit()
transfer()
withdraw()
decodeDisclosure()
```

Low-level gateway interface 구현은 고급 앱에서만 필요해야 합니다.

`ClairveilNoteStore`는 interface여야 합니다. SDK는 serializer, merge helper, rollback helper,
sample storage를 제공할 수 있지만, production app은 자체 encrypted DB와 backup policy를 선택해야 합니다.

## Shared Gateway Interface

```kotlin
interface ClairveilChainGateway {
    suspend fun getConfig(): ClairveilChainConfig
    suspend fun getTreeState(): TreeState
    suspend fun getMerklePath(commitment: Bytes32): MerklePath
    suspend fun isNullifierUsed(nullifier: Bytes32): Boolean
    suspend fun scanEvents(cursor: ScanCursor): ScanPage
    suspend fun submitDeposit(request: DepositSubmitRequest): TxResult
    suspend fun submitTransfer(request: TransferSubmitRequest): TxResult
    suspend fun submitWithdraw(request: WithdrawSubmitRequest): TxResult
}
```

구현체:

```kotlin
class CosmosClairveilChainGateway : ClairveilChainGateway
class EvmClairveilChainGateway : ClairveilChainGateway // in io.clairveil.evm
```

## Core에 들어가면 안 되는 것

`io.clairveil.core`에 아래 요소를 넣지 않습니다.

- `clair1` transparent account logic.
- `uclair` string denomination assumptions.
- Cosmos LCD URLs.
- Cosmos `TxRaw`, `SignDoc`, `AuthInfo`.
- EVM RPC URLs.
- EVM precompile address.
- ABI calldata encoding.
- Android UI state.
- Retrofit/Ktor/OkHttp concrete clients.
- Room or another mandatory storage engine.

Core에 들어갈 수 있는 것:

- chain-independent이거나 명시적으로 config되는 shielded address format.
- base-unit integer amount.
- asset id derivation.
- Cosmos event 또는 EVM log에서 정규화된 event model.
- exact-match withdraw planning.
- transfer 2-input/2-output planning.
- disclosure payload encode/decode/verify helper.

## 필수 Compatibility Gate

라이브러리를 release하기 전 Android test는 Clairveil conformance fixture를 반드시 replay해야 합니다.

```text
clairveil/x/privacy/client/sdk/conformance/testdata
```

최소 확인 항목:

- root seed, spend/view/disclosure key, shielded address가 Go fixture와 일치.
- transfer/withdraw payload hash가 Go/JS fixture와 일치.
- prover request/response version과 payload hash validation이 HTTP contract와 일치.
- valid fixture에서 user/audit disclosure decode 결과가 `verified=true`.
- note scan/decryption이 deposit과 shielded transfer event shape를 처리.

## Current Prototype Mapping

Prototype mapping:

- `ClairveilCrypto.kt` 대부분은 `io.clairveil.core`가 됩니다.
- `ClairveilTxBroadcaster.kt`는 `io.clairveil.cosmos` 전용이 됩니다.
- `ClairveilPrivacyClient.kt`는 `io.clairveil.cosmos`, `io.clairveil.evm`, `io.clairveil.prover`로 나뉩니다.
- `ClairveilWalletService.kt`는 high-level service가 되되 Cosmos-only wallet source 가정은 제거합니다.
