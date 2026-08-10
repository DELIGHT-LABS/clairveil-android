# clairveil-android

Android/Kotlin SDK design notes for Clairveil privacy features.

This repository is intended to turn the current native Android prototype into one reusable Android
library first. The implementation starts from the Clairveil reference chain contracts and includes
the Clairveil EVM precompile path under the same SDK artifact.

Initial published artifact:

```text
io.clairveil:clairveil-android
```

Internal package boundaries:

- `io.clairveil.core`: chain-agnostic privacy primitives and workflow logic.
- `io.clairveil.cosmos`: Cosmos SDK chain client for existing/local Clairveil modules.
- `io.clairveil.evm`: EVM precompile client surface for EVM-facing chains.
- `io.clairveil.prover`: remote prover API client.
- `io.clairveil.storage`: note-store interfaces and helpers.
- `io.clairveil.conformance`: fixture-based compatibility tests against the Go/JS contracts.

The important design rule is simple: privacy math lives in core packages, chain submission lives in
chain-specific packages. The code should be laid out so these packages can later become separate
Gradle/Maven modules if that becomes worth the extra release complexity.

## Implementation Priority

```text
Stable first:
  io.clairveil.core
  io.clairveil.prover
  io.clairveil.cosmos
  io.clairveil.storage
  io.clairveil.conformance

Clairveil EVM:
  io.clairveil.evm
```

The current Clairveil EVM adapter follows the Clairveil-compatible Maroo testnet precompile ABI:

- precompile address
- deposit/transfer/withdraw/single-proof batch-transfer ABI
- direct and relayed withdraw helpers
- event topics
- Cosmos REST query surface for tree/nullifier/Merkle/event scanning
- amount model
- all-private, public, and recipient-encrypted user disclosure options
- transfer disclosure decoding from EVM transaction calldata
- prover payload hash compatibility
- auto-plan step APIs for manual transaction approval flows

For EVM-facing chains, state-changing privacy calls are expected to be direct EOA transactions
unless the configured precompile explicitly supports another sender model. The configured SDK denom
must match the chain's native privacy coin denom.

## Documents

- [Architecture](docs/ARCHITECTURE.md) / [KR](docs/ARCHITECTURE_KR.md)
- [Module Design](docs/MODULE_DESIGN.md) / [KR](docs/MODULE_DESIGN_KR.md)
- [Clairveil EVM Precompile](docs/EVM_PRECOMPILE.md) / [KR](docs/EVM_PRECOMPILE_KR.md)
- [Android EVM Privacy Integration Guide](docs/ANDROID_EVM_PRIVACY_INTEGRATION.md) /
  [KR](docs/ANDROID_EVM_PRIVACY_INTEGRATION_KR.md)
- [Cosmos SDK Adapter](docs/COSMOS_SDK_ADAPTER.md) / [KR](docs/COSMOS_SDK_ADAPTER_KR.md)
- [Distribution and R8](docs/DISTRIBUTION_AND_R8.md) / [KR](docs/DISTRIBUTION_AND_R8_KR.md)
- [Porting from Multichain Android](docs/PORTING_FROM_MULTICHAIN_ANDROID.md) /
  [KR](docs/PORTING_FROM_MULTICHAIN_ANDROID_KR.md)
- [Validation Summary](docs/VALIDATION_SUMMARY.md) / [KR](docs/VALIDATION_SUMMARY_KR.md)
- [Secure Memory and Secret Lifecycle Future Work](docs/SECURE_MEMORY_FUTURE_WORK.md) /
  [KR](docs/SECURE_MEMORY_FUTURE_WORK_KR.md)

## Short Direction

Apps should initially consume one artifact:

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
```

## Current Implementation Status

The repository now contains the initial single-artifact Android library implementation:

```text
clairveil/src/main/java/io/clairveil/core
clairveil/src/main/java/io/clairveil/prover
clairveil/src/main/java/io/clairveil/cosmos
clairveil/src/main/java/io/clairveil/storage
clairveil/src/main/java/io/clairveil/conformance
clairveil/src/main/java/io/clairveil/evm
```

Local verification:

```bash
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:testDebugUnitTest :clairveil:ktlintCheck
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:assembleRelease
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

The `:clairveil` module publishes the single artifact `io.clairveil:clairveil-android`.

Current upstream compatibility baseline: Clairveil `v0.4.0`.

The Cosmos transaction path is wired through `CosmosTxEncoder` so generated
`clairveil.privacy.v1` protobuf bindings can be added without leaking chain-specific encoding into
`io.clairveil.core`.

Current runtime contracts covered by the SDK:

- `privacy_scan` v2 cursor storage and event/output accumulation.
- fail-closed typed `privacy_scan` v2 page validation against the requested cursor and limits.
- `privacy_scan` v2 canonical field, public disclosure digest, terminal page, and validation-state checks.
- fail-closed nullifier status refresh through batch `checkNullifiers`.
- atomic note-store scan commits for notes, spent states, cursors, and scan validation state.
- note reservation lifecycle for concurrent transfer, withdraw, relayed withdraw, and batch transfer planning.
- Cosmos `MsgBatchTransfer` payload/prover/submit flow.
- relayed withdraw submission validation against chain block time via `chainNowUnix`.
- EVM precompile calldata/event support for the current Clairveil-compatible Maroo testnet ABI.
- high-level single-proof EVM batch planning plus low-level direct/authorized batch ABI support.
- canonical `POST /v1/prover/deposit` request/response binding with strict 164-byte BN254 proof
  validation, typed HTTP errors, and prover runtime health/readiness inventory.

There is no BOM in the first release line. Keep package boundaries strict internally so a future
release can split `core`, `cosmos`, `prover`, and `evm` into separate artifacts without redesigning
the API.

Recommended public entry points after the stable packages exist:

```kotlin
val client = ClairveilCosmosClient.create(
    config = ClairveilCosmosConfig(...),
    signer = CosmosSignerAdapter(...)
)

val material = client.deriveAccount(rootSeed)
val scan = client.scanNotes(material)
val tx = client.deposit(amount = "1.0", material = material)
```

Advanced apps can inject their own RPC, signer, storage, and prover implementations.

For EVM-facing chains, `ClairveilEvmClient` and `ClairveilEvmWalletClient` mirror the Cosmos
high-level flow while submitting state-changing privacy operations through the Clairveil EVM
precompile ABI. The SDK owns privacy payloads, proof requests, precompile calldata, auto-planning,
and prepared relayed-withdraw payloads; host apps still own wallet key custody, signing UX,
endpoint selection, persistent note/reservation storage, and any production relayer service.
