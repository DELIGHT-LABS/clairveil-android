# Native Audit Proof Verifier

The JNI verifier uses the BN254 Groth16 backend from Consensys gnark v0.14.0 and
gnark-crypto v0.19.2, matching Clairveil v0.6.1. Both are Apache-2.0 licensed.
The verifier does not contain Clairveil proving artifacts, proving keys or production verification keys.

The shared library also includes the Go runtime (BSD-3-Clause) and transitive Go dependencies.
Their available upstream license/notice files are included alongside this notice under
META-INF/clairveil-native. The native go.mod and go.sum pin the dependency graph.

Source: https://github.com/DELIGHT-LABS/clairveil-android/tree/main/clairveil/native/auditverifier
gnark: https://github.com/Consensys/gnark/tree/v0.14.0
gnark-crypto: https://github.com/Consensys/gnark-crypto/tree/v0.19.2

This is not an independent security audit of gnark, the pinned Clairveil circuits, their trusted
setup or downstream chain deployment. Public test proof vectors use a development-only setup.
