# Native Audit Proof Verifier and Prover

The JNI verifier and on-device prover use the BN254 Groth16 backend from Consensys gnark v0.14.0 and
gnark-crypto v0.19.2, matching Clairveil v0.6.1. Both are Apache-2.0 licensed.
32-bit Android builds fix the alignment of gnark’s BN254 solver counter. Android ARM
builds optimize public point decoding; ARMv7 also specializes BN254 field arithmetic.
These build-time modifications apply only to private copies of the pinned dependencies.
The shared library does not contain Clairveil constraint-system artifacts, proving keys or
production verification keys. On-device proving reads app-private circuit artifacts and checks
their SHA-256 against host-supplied trust pins; the library does not download artifacts.

The shared library also includes the Go runtime (BSD-3-Clause) and transitive Go dependencies.
Their available upstream license/notice files are included alongside this notice under
META-INF/clairveil-native. The native go.mod and go.sum pin the dependency graph.

Source: https://github.com/DELIGHT-LABS/clairveil-android/tree/main/clairveil/native/auditverifier
gnark: https://github.com/Consensys/gnark/tree/v0.14.0
gnark-crypto: https://github.com/Consensys/gnark-crypto/tree/v0.19.2

This is not an independent security audit of gnark, the pinned Clairveil circuits, their trusted
setup or downstream chain deployment. Public test proof vectors use a development-only setup.
