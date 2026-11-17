# Clairveil Android

Android/Kotlin wallet SDK targeting the Clairveil **v0.6.1 V2 audit-field contract**.
One Android library module and one Maven artifact:

```kotlin
implementation("io.clairveil:clairveil-android:<version>")
```

## Wallet API

Start with the [wallet developer guide](docs/WALLET_API.md) ([한국어](docs/WALLET_API_KR.md)).
A home screen needs an unlocked privacy account, authenticated network configuration, note storage
and a recovery backend. It does **not** need a signer, prover, verification keys or EVM ABI:

```kotlin
val home = ClairveilWalletReader.open(restEndpoint, network, material, notes, recovery, reservationIndex)
val balance = home.refreshBalance(asset)
// available is null for an incomplete scan, missing evidence, or an unattached reservation index.

val wallet = cosmosClient.wallet(network, material, storage, proving) // Also a ClairveilWalletReader.
// Prepare only after consent to send private witness data to this trusted prover.
wallet.prepareTransferStep(payment, expiresAtUnix).use { step ->
    if (approve(step)) step.submit() // approve is your wallet's UI. No approval, no transaction.
}
```

Each preparation represents **one transaction**, not approval for an automatic sequence.
An unused step is discarded on leaving `use`, including cancellation; explicit submit/discard/handoff remain available.
Never retry an ambiguous submission with a new signature.

## Included

- V2 typed scan, atomic cursor/checkpoint storage, batch nullifier refresh and reservation reconciliation.
- uint128 notes, balances without a uint128 wallet-total cap, strict note/disclosure envelopes.
- Explicit deposit, 2x2 transfer/helper steps, one-proof batch transfer and direct/relayed final withdrawal.
- Audit key/runtime identity checks, immutable public inputs, secret-attempt cleanup and native Groth16 verification.
- Cosmos V2 protobuf/sign/broadcast support and an explicit downstream EVM V2 ABI adapter boundary.

V1 transaction/prover/note codecs and event/log scanning fallbacks have been removed.
Protocol labels that still contain `v1`, including the current circuit IDs, hash domains and scan cursor type,
remain unchanged when required by v0.6.1.

## Deployment Status

This is an experimental integration SDK, not a production-readiness claim.
The bundled public-data proof verifier is real; it is not an embedded prover or a secure secret-memory kernel.
`JvmClairveilCryptography.forDevelopmentOnly()` is explicit development/conformance code.
Production secret operations require a reviewed backend implementing `ClairveilCryptography`.

The reference Cosmos V2 wire contract is implemented. EVM deployment owners must supply an authenticated,
reviewed `EvmV2AbiAdapter`; this repository does not invent an upstream V2 ABI or reuse the removed V1 ABI.
A deployed Maroo V1 precompile is not automatically compatible with this V2-only wallet.

## Documentation

- [Architecture](docs/ARCHITECTURE.md) · [한국어](docs/ARCHITECTURE_KR.md)
- [Package boundaries](docs/PACKAGE_LAYOUT.md) · [한국어](docs/PACKAGE_LAYOUT_KR.md)
- [Single artifact and future modules](docs/MODULE_DESIGN.md) · [한국어](docs/MODULE_DESIGN_KR.md)
- [Wallet integration](docs/WALLET_API.md) · [한국어](docs/WALLET_API_KR.md)
- [Cosmos adapter](docs/COSMOS_SDK_ADAPTER.md) · [한국어](docs/COSMOS_SDK_ADAPTER_KR.md)
- [EVM adapter](docs/EVM_PRECOMPILE.md) · [한국어](docs/EVM_PRECOMPILE_KR.md)
- [V2 transactions](docs/V2_TRANSACTIONS.md) · [한국어](docs/V2_TRANSACTIONS_KR.md)
- [V2 notes and disclosure](docs/V2_NOTES_AUDIT_DISCLOSURE.md) · [한국어](docs/V2_NOTES_AUDIT_DISCLOSURE_KR.md)
- [V2 runtime and scan](docs/V2_RUNTIME_AND_SCAN.md) · [한국어](docs/V2_RUNTIME_AND_SCAN_KR.md)
- [Prover contract](docs/V2_PROVER.md) · [한국어](docs/V2_PROVER_KR.md)
- [Bundled proof verification](docs/NATIVE_PROOF_VERIFICATION.md) · [한국어](docs/NATIVE_PROOF_VERIFICATION_KR.md)
- [Amounts](docs/AMOUNTS.md) · [한국어](docs/AMOUNTS_KR.md)
- [Distribution and R8](docs/DISTRIBUTION_AND_R8.md) · [한국어](docs/DISTRIBUTION_AND_R8_KR.md)
- [Validation](docs/VALIDATION_SUMMARY.md) · [한국어](docs/VALIDATION_SUMMARY_KR.md)
- [Local Cosmos V2 E2E](docs/COSMOS_V2_LOCAL_E2E.md) · [한국어](docs/COSMOS_V2_LOCAL_E2E_KR.md)
- [Future secure-memory work](docs/SECURE_MEMORY_FUTURE_WORK.md) · [한국어](docs/SECURE_MEMORY_FUTURE_WORK_KR.md)

## Development

SDK source builds require a compatible Go toolchain, JDK and the configured Android NDK.
AAR consumers do not need Go or NDK. See [native verification](docs/NATIVE_PROOF_VERIFICATION.md).

```sh
./gradlew :clairveil:ktlintCheck :app:ktlintCheck
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:lintDebug :clairveil:assembleRelease :clairveil:releaseSourcesJar
./gradlew :clairveil:connectedDebugAndroidTest
```

The unpublished [sample app](app/README.md) ([한국어](app/README_KR.md)) exercises the public wallet API on a
disposable Cosmos V2 localnet. Device provisioning is opt-in; no accounts, endpoints or proving keys are bundled in the AAR.
