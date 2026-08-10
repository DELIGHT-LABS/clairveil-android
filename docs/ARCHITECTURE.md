# Architecture

## Goal

`clairveil-android` should expose Clairveil privacy features as one Android/Kotlin library first
without locking apps into one chain surface.

The same privacy workflow must support:

- Cosmos SDK module access, used by the current local Clairveil prototype.
- EVM precompile access, expected for Clairveil EVM because Clairveil EVM exposes an EVM surface to users.

The current target includes both the Clairveil reference Cosmos contract and the Clairveil EVM privacy
precompile ABI.

Initial Maven artifact:

```text
io.clairveil:clairveil-android
```

Internal packages should keep strict boundaries:

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.evm
io.clairveil.storage
io.clairveil.conformance
```

## Core Principle

Separate the system into two layers.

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

The core layer must not know whether the final transaction is a Cosmos `MsgTransfer` or an EVM precompile call.
It may decrypt normalized events, but it must not fetch Cosmos REST pages or EVM logs directly.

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

The EVM package submits Clairveil EVM privacy transactions through ABI calldata and reuses the Cosmos REST
query surface for tree, Merkle path, nullifier, and event scanning.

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

For Cosmos:

```text
proof + payload
  -> MsgDeposit / MsgTransfer / MsgWithdraw
  -> Cosmos TxRaw
  -> REST/gRPC broadcast
```

For EVM:

```text
proof + payload
  -> current Clairveil-compatible privacy precompile ABI calldata
  -> tx.to = privacy precompile
  -> EVM signed transaction
  -> eth_sendRawTransaction
```

## Event Scan Model

Current Clairveil/Cosmos note sync prefers the typed REST/gRPC-gateway query:

```text
POST /clairveil/privacy/v1/privacy_scan
```

The SDK persists the full typed cursor and cross-page validation state atomically with recovered
notes and nullifier statuses. Legacy event pages are used only when typed scan is unavailable.

For Clairveil EVM, the SDK can use the same typed projection or scan the precompile through:

```text
eth_getLogs
or
Blockscout or a custom indexer
```

The current scanner also recovers payload details from EVM transaction calldata because the compact
events do not contain complete encrypted notes and nullifiers.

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

The app should call high-level methods:

```kotlin
deriveAccount()
scanNotes()
deposit()
transfer()
withdraw()
decodeDisclosure()
```

Only advanced apps should need to implement lower-level gateway interfaces.

`ClairveilNoteStore` should be an interface. The SDK may provide serializers, merge helpers,
rollback helpers, and sample storage, but production apps should choose their own encrypted DB and
backup policy.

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

Implementations:

```kotlin
class CosmosClairveilChainGateway : ClairveilChainGateway
class EvmClairveilChainGateway : ClairveilChainGateway // in io.clairveil.evm
```

## What Must Stay Out of Core

Do not put these into `io.clairveil.core`:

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

Core may contain:

- shielded address format, if it is chain-independent or explicitly configured.
- amount as base-unit integer.
- asset id derivation.
- event models normalized from Cosmos events or EVM logs.
- exact-match withdraw planning.
- transfer 2-input/2-output planning.
- disclosure payload encode/decode/verify helpers.

## Required Compatibility Gate

Before any library release, Android tests must replay Clairveil conformance fixtures from:

```text
clairveil/x/privacy/client/sdk/conformance/testdata
```

Minimum checks:

- root seed, spend/view/disclosure keys, and shielded address match Go fixtures.
- transfer and withdraw payload hashes match Go/JS fixtures.
- prover request/response version and payload hash validation match the HTTP contract.
- user and audit disclosure decode with `verified=true` for valid fixtures.
- note scan/decryption handles deposit and shielded transfer event shapes.

## Current Prototype Mapping

Prototype mapping:

- `ClairveilCrypto.kt` mostly becomes `io.clairveil.core`.
- `ClairveilTxBroadcaster.kt` becomes `io.clairveil.cosmos` only.
- `ClairveilPrivacyClient.kt` splits into `io.clairveil.cosmos`, `io.clairveil.evm`, and `io.clairveil.prover`.
- `ClairveilWalletService.kt` becomes a high-level service but loses Cosmos-only wallet source assumptions.
