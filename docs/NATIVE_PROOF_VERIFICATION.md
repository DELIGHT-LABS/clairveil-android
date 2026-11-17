# Bundled Groth16 Proof Verification

## Scope

`prover.v2.gnark.GnarkAuditProofVerifier` performs actual local BN254 Groth16 verification.
`AuditFieldProofSession` uses it by default. Applications no longer need to implement a verifier
to use the default V2 session, but the `AuditProofVerifier` port remains replaceable.

The engine calls the same gnark `v0.14.0` / gnark-crypto `v0.19.2` BN254 backend used by Clairveil
`v0.6.1` (`fad307abddd0daa1c880f2e423668f5c58a0e578`). It does not implement a new pairing algorithm,
download code, call a remote verifier or accept a framing-only success.

**This is a verifier, not an embedded prover.** The trusted Prover service still constructs proofs
from full witnesses. The JNI engine receives only the public VK, public witness and proof. It does
not receive a wallet seed, signing key, full witness or note plaintext. This also does not implement
the [future native secret-memory kernel](SECURE_MEMORY_FUTURE_WORK.md).

## Integration

```kotlin
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = configuredWitnessProvider,
    snapshots = trustedSnapshotSource,
    artifacts = independentlyPinnedArtifacts
)
val verified = session.prove(prepared)
```

For an explicitly supplied engine, use `verifier = GnarkAuditProofVerifier()`.
An alternative injected verifier must perform real local verification; test-only always-true
implementations must never be used by a wallet. Engine load failure throws an SDK unsupported-operation
error and cannot produce `VerifiedAuditProof`. Invalid proof data returns false, which the session
turns into `INVALID_PROVER_RESPONSE`.

Artifact selection remains mandatory. `AuditVerifierArtifacts` authenticates manifest bytes, schema
hashes and circuit-specific VK checksums against independent trust pins. The session supplies that
exact VK and locally reconstructed PI23 to the engine, then rechecks freshness after verification.
Low-level `verify` checks the mathematical relation under its supplied key; it does not discover a
chain's trusted key or prove the key's circuit identity. No production/test VK is baked into the AAR.
The upstream development-artifact marker and explicit development opt-in remain enforced.

## Native Boundary

Sources are under [`clairveil/native/auditverifier`](../clairveil/native/auditverifier).
The module is verifier-only and has no dependency on the Clairveil node, Cosmos SDK, EVM or an endpoint.

| Input | Accepted contract |
| --- | --- |
| Circuit | The four pinned V2 audit-field circuit kinds |
| VK | Canonical compressed gnark VK, 24 G1 public-wire coefficients, 1068 bytes |
| Public witness | Exactly 23 public, zero secret fields; 748 bytes including gnark header |
| Proof | Canonical 164-byte BN254 Groth16 frame, no commitment extensions |

Bounds and allocation counts are checked before gnark deserialization. Field decoding is canonical,
not modular reduction. Safe point/subgroup decoding and reserialization equality are required.
Degenerate essential VK points are rejected. Actual acceptance calls gnark's Groth16 verification
equation, not just a curve/byte-format check. Neither `UnsafeReadFrom` nor subgroup-check bypasses
are used in product code.

JNI copies three fixed-size public buffers without pinning Java critical arrays during Go execution.
No Go pointer is returned or retained by Kotlin. Verification runs on `Dispatchers.Default`, with
two concurrent workers shared across verifier instances and cancellation checks before/after the
native call. Cancellation cannot interrupt an already-running pairing calculation; it prevents
returning success after the call. There is no key/proof cache or secret-memory guarantee implied here.

## Packaging And Build

The existing single AAR includes `libclairveil_audit_verifier.so` for `arm64-v8a`, `armeabi-v7a`,
`x86_64` and `x86`. The Android compilation target remains API 23. No extra Android module or Maven
artifact is required. AAR consumers do not need Go or the NDK.

SDK maintainers need Go compatible with `go 1.25.13`, the configured NDK `27.0.12077973`, and a JDK
with JNI headers. Validation used Go `1.26.4` and JDK 21. macOS/Linux host JNI tests compile the same
Go/C sources as Android. `CLAIRVEIL_GO` can select a maintained Go executable; its version is a native
build input. Dependencies are locked by native `go.mod`/`go.sum`; source generation is not required
for ordinary tests. A cold native build may download those pinned Go modules.

`buildAuditVerifierAndroid` builds the four ABIs; `buildAuditVerifierHost` supports JVM tests.
`verifyAuditVerifierBinaries` checks the JNI export and 16 KB-compatible ELF LOAD segments for each
ABI. The linker uses explicit 16 KB alignment, following [Android's native-library guidance](https://developer.android.com/guide/practices/page-sizes).
Consumer rules preserve native method/class names. Native source is included in the source JAR;
dependency/runtime license notices are generated under `META-INF/clairveil-native` in the AAR.
Test fixtures, full witnesses, R1CS and proving keys are excluded from release artifacts.

## Real Proof Validation

`privacy_groth16_v2_go_v0_6_1.json` is separate from the older framing-only mock fixtures.
Its proofs are actually generated and verified using the exact upstream circuits and a fresh,
explicitly development-only setup. The input witnesses come from Android normal-note tests, including
a `2^64` amount, real note commitments/signatures and a synthetic depth-32 tree. The batch circuit
has 16/32 capacity with two active inputs/outputs in this fixture. This is not chain membership or
production setup evidence.

The fixture also contains synthetic full witness/preparation data for a default-session replay test.
Those test secrets never cross the public-only verifier JNI boundary and are not wallet data or
an SDK persistence API. Regeneration writes large R1CS/PK/VK files only to ignored build directories.

```sh
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.JvmAuditWitnessBuilderTest
bash tools/generate-real-proof-fixture.sh /path/to/clairveil
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.GnarkAuditProofVerifierTest
./gradlew :clairveil:connectedDebugAndroidTest
```

The real tests verify all four proofs, each of 23 changed public inputs, wrong circuit keys,
on-curve but unrelated proof/VK points, malformed counts/frames, framing-only infinity proofs,
concurrent calls and cancellation. Default sessions verify real proofs without an injected verifier
and reject a Prover that echoes correct metadata around an unrelated real proof. Go tests additionally
exercise G2 outside the prime subgroup, canonical field limits, race detection and bounded fuzzing.

Device instrumentation was run on Android 16/API 36 arm64, with four tests passing. That environment
uses 4 KB pages; 16 KB compatibility was checked structurally, not on a 16 KB runtime. Other ABIs were
cross-compiled and inspected, not executed on physical devices. These are cryptographic and SDK tests,
not live node/transaction or full wallet E2E tests.

## Security Limits

The gnark verifier is reused, not independently audited here. Verifying a proof does not validate
the circuit's design, trusted setup, node honesty, audit-key custody or deployment compatibility.
It cannot undo secret exposure to a Prover that received the full witness.

The symbol-level vulnerability scan found no reachable vulnerable function in `internal/verifier`
for the tested dependency graph. The advisory database still reports module/package-level entries,
including the installed Go toolchain; this is not a clean-bill-of-health claim for all dependencies.
Review upstream advisories and use a maintained Go toolchain before a production release. A dependency
or serialization upgrade must be checked against the pinned chain artifacts, not silently substituted.
