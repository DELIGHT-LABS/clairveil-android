# On-device proof verification

[한국어](NATIVE_PROOF_VERIFICATION_KR.md) · [Prover protocol](V2_PROVER.md)

`AuditFieldProofSession` uses `GnarkAuditProofVerifier` to check BN254 Groth16 proofs on-device.
The verifier receives the proof, public inputs and a pinned verification key, not wallet keys or a private witness.

## Inputs and failures

| Input | Accepted format |
| --- | --- |
| Circuit | Deposit, withdraw, transfer or batch for the configured V2 circuit set |
| Verification key | Canonical compressed gnark encoding, 24 G1 public-wire coefficients, 1,068 bytes |
| Public witness | Exactly 23 public fields and no secret fields; 748 bytes including the header |
| Proof | Canonical 164-byte BN254 Groth16 encoding without commitment extensions |

Supply the deployment’s manifest and verification keys through `AuditVerifierArtifacts`; the AAR
does not bundle them. The session matches the keys and schemas to trusted circuit identities and
constructs public inputs from the intended transaction.

An invalid proof produces `INVALID_PROVER_RESPONSE`. If the native verifier cannot load, the SDK
fails with `UNSUPPORTED_OPERATION`; it does not use a remote verifier. Cancelling a call discards its
result even if the native pairing operation has already started.

## Build and test

The AAR includes `libclairveil_audit_verifier.so` for arm64-v8a, armeabi-v7a, x86_64 and x86 on
Android API 23 or later. You do not need Go or the NDK to consume it. See
[installation and R8](DISTRIBUTION_AND_R8.md) and the
[development proof vectors](../clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json).

A valid proof does not establish trusted-setup integrity, verify a node’s state or show that the
prover deleted its witness.
