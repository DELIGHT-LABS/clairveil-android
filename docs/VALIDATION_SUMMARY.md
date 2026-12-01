# What has been tested

[한국어](VALIDATION_SUMMARY_KR.md) · [Local Cosmos walkthrough](COSMOS_V2_LOCAL_E2E.md)

Reference: Clairveil **v0.6.1** (`fad307abddd0daa1c880f2e423668f5c58a0e578`), audit Suite 2. An offline test, a local transaction and a production deployment are different kinds of evidence.

| Check | What it establishes |
| --- | --- |
| [JVM tests](../clairveil/src/test/java/io/clairveil) | Amount limits, note/Disclosure formats, scan/cursor persistence, fail-closed spent checks, atomic reservations, planning, approval, cancellation and ambiguous broadcast recovery. Cosmos bytes are compared with Go fixtures. EVM guard tests cover deployment, simulation, value, signer and receipts. |
| [Real proof vectors](NATIVE_PROOF_VERIFICATION.md) | The bundled verifier accepts all four operation types from a development setup. Changing the public inputs, verification key or proof must fail. Synthetic codec fixtures alone do not establish proof validity. |
| [Local Cosmos node and prover](COSMOS_V2_LOCAL_E2E.md) | The recorded run committed 17 transactions: 12 for the wallet flow, 3 for full batch capacity (16 inputs/32 outputs), 2 for recovery. It checked fees, scanned balances, nullifiers and Disclosure, including a lost acknowledgement. The relayer was a separate local signer, not a service. |
| [Sample app](../app/README.md) | Local wallet and storage examples, plus unsigned testnet replay/simulation. A host preflight is not an Android Keystore or UI test; a simulated testnet deposit is not a broadcast. |
| Android packaging | Four ABIs are compiled and checked for JNI exports and 16 KB ELF alignment. Instrumentation has run on API 36 arm64 with 4 KB pages. A minified APK build checks R8 packaging, not execution on a minified or 16 KB-page device. |

V1 fixtures under [history](../clairveil/src/test/resources/conformance/history/v1) document old formats. They are not evidence of V1 support.

## Reproduce

From the SDK checkout, run offline-behavior checks (Gradle may need network to download dependencies):

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

For **live** tests, follow the [node/prover steps](COSMOS_V2_LOCAL_E2E.md). To run JNI instrumentation on an attached device, use `./gradlew :clairveil:connectedDebugAndroidTest`. Live suite reports are kept separate from ordinary JVM test results. To inspect the published AAR and source JAR, see [distribution](DISTRIBUTION_AND_R8.md).

## What this does not certify

No independent cryptographic audit, production trusted setup, constant-time JVM secret handling or production relay service is claimed. Local verification cannot undo disclosure of a witness to its prover. Checking pinned-height responses is not a light client. In-memory stores do not establish a host database's crash durability; test your own store and real network before deployment.
