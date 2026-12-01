# On-device proof verification

[한국어](NATIVE_PROOF_VERIFICATION_KR.md) · [Prover protocol](V2_PROVER.md)

`AuditFieldProofSession` verifies BN254 Groth16 proofs locally with `GnarkAuditProofVerifier`. The prover **creates** the proof from private inputs. The verifier **checks** the proof using public inputs and the pinned verification key. Wallet keys, decrypted notes and the full witness never enter the verifier.

## Inputs and failures

| Input | Accepted format |
| --- | --- |
| Circuit | Deposit, withdraw, transfer or batch for the configured V2 circuit set |
| Verification key | Canonical compressed gnark encoding, 24 G1 public-wire coefficients, 1,068 bytes |
| Public witness | Exactly 23 public fields and no secret fields; 748 bytes including the header |
| Proof | Canonical 164-byte BN254 Groth16 encoding without commitment extensions |

Supply the manifest and verification keys through `AuditVerifierArtifacts`; they are not bundled in the AAR. The session matches the keys and public-input schemas to independently trusted circuit identities, constructs the public inputs from the intended transaction and checks freshness again after verification. A mathematically valid proof under the wrong key does not authorize a transaction.

Invalid proofs produce `INVALID_PROVER_RESPONSE`. If the native verifier cannot load, the SDK reports an unsupported operation; it does not contact a remote verifier. The native code checks sizes, canonical field and point encodings, subgroup membership and the pairing equation. Verification runs on `Dispatchers.Default` with two shared workers. A running pairing cannot be interrupted, but a cancelled call does not return success.

## Build and test

The AAR includes `libclairveil_audit_verifier.so` for arm64-v8a, armeabi-v7a, x86_64 and x86 (minimum Android API 23). Go and the NDK are required to build the SDK from source, not to use the AAR. See [installation and packaging](DISTRIBUTION_AND_R8.md) for toolchain versions and R8 rules. The [native module](../clairveil/native/auditverifier) pins gnark v0.14.0 and gnark-crypto v0.19.2 for Clairveil v0.6.1. `CLAIRVEIL_GO` selects the Go executable.

```sh
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.GnarkAuditProofVerifierTest
./gradlew :clairveil:connectedDebugAndroidTest
./gradlew :clairveil:verifyAuditVerifierBinaries
```

The [development vectors](../clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json) contain valid proofs for all four circuits, including a `2^64` amount. Tests also reject changed public inputs, wrong keys, unrelated curve points and malformed frames. To regenerate the vectors, run `JvmAuditWitnessBuilderTest` and then `bash tools/generate-real-proof-fixture.sh /path/to/clairveil`. These files are not packaged in the AAR.

Verification does not establish that a trusted setup is secure, a node is honest or the prover discarded its witness. Check updated dependencies against the deployed circuit artifacts. For the distinction between device, binary-alignment and live transaction tests, see [validation](VALIDATION_SUMMARY.md).
