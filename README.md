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

The current Clairveil EVM adapter follows the `private/introduce-privacy` precompile ABI:

- precompile address
- deposit/transfer/withdraw ABI
- event topics
- Cosmos REST query surface for tree/nullifier/Merkle/event scanning
- amount model
- prover payload hash compatibility

## Documents

- [Architecture](docs/ARCHITECTURE.md)
- [Module Design](docs/MODULE_DESIGN.md)
- [Clairveil EVM Precompile](docs/EVM_PRECOMPILE.md)
- [Cosmos SDK Adapter](docs/COSMOS_SDK_ADAPTER.md)
- [Porting From multichain-android](docs/PORTING_FROM_MULTICHAIN_ANDROID.md)
- [Distribution and R8](docs/DISTRIBUTION_AND_R8.md)
- [Validation Summary](docs/VALIDATION_SUMMARY.md)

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
app/src/main/java/io/clairveil/sample
```

Local verification:

```bash
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:test :app:test
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:assembleRelease :app:assembleDebug
ANDROID_HOME=/path/to/Android/sdk ./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

The `:clairveil` module publishes the single artifact `io.clairveil:clairveil-android`. The `:app`
module is a small sample app that depends on `project(":clairveil")` and exercises the SDK locally.

The Cosmos transaction path is wired through `CosmosTxEncoder` so generated
`clairveil.privacy.v1` protobuf bindings can be added without leaking chain-specific encoding into
`io.clairveil.core`.

There is no BOM in the first release line. Keep package boundaries strict internally so a future
release can split `core`, `cosmos`, `prover`, and `evm` into separate artifacts without redesigning
the API.

Recommended public entry points after the stable packages exist:

```kotlin
val client = ClairveilCosmosClient.create(
    config = ClairveilCosmosConfig(...),
    signer = CosmosSignerAdapter(...)
)

val account = client.deriveAccount()
val scan = client.scanNotes()
val txHash = client.deposit(amount = "1.0")
```

Advanced apps can inject their own RPC, signer, storage, and prover implementations.

For EVM-facing chains, `ClairveilEvmClient` mirrors the Cosmos high-level flow while submitting
state-changing privacy operations through the Clairveil EVM precompile ABI.
