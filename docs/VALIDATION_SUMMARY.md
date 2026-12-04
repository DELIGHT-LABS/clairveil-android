# Test coverage

[한국어](VALIDATION_SUMMARY_KR.md) · [Local Cosmos walkthrough](COSMOS_V2_LOCAL_E2E.md)

Reference: Clairveil **v0.6.1** (`fad307abddd0daa1c880f2e423668f5c58a0e578`), audit Suite 2. An offline test, a local transaction and a production deployment are different kinds of evidence.

| Check | What it establishes |
| --- | --- |
| [JVM tests](../clairveil/src/test/java/io/clairveil) | Amount limits, note/Disclosure formats, scan/cursor persistence, fail-closed spent checks, atomic reservations, planning, approval, cancellation and ambiguous broadcast recovery. Cosmos bytes are compared with Go fixtures. EVM tests cover deployment, simulation, value, signer and receipts. Receipt recovery is tested with a different wire format from the sample chain. Each chain integration tests its own ABI against independent vectors. |
| [Real proof vectors](NATIVE_PROOF_VERIFICATION.md) | The bundled verifier accepts all four operation types from a development setup. Changing the public inputs, verification key or proof must fail. Synthetic codec fixtures alone do not establish proof validity. |
| [Local Cosmos node and prover](COSMOS_V2_LOCAL_E2E.md) | Exercises deposits, scans, transfer, 16-input/32-output batch, withdrawals and lost-acknowledgement recovery. It checks fees, balances, spent evidence and Disclosure. The final sponsored withdrawal uses a separate local signer, not a relay service. |
| [Sample app](../app/README.md) | Local wallet and storage examples. Testnet simulation uses a fresh, unsigned deposit from your own profile; it does not broadcast. |
| Android packaging and devices | Packaging checks all four native ABIs for the JNI export and 16 KB ELF alignment. Device tests run the native verifier. A minified build or an alignment check alone does not establish execution on a minified or 16 KB-page device. |

## Reproduce

From the SDK checkout, run offline-behavior checks (Gradle may need network to download dependencies):

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyChainNeutralAar :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

For **live** tests, follow the [node/prover steps](COSMOS_V2_LOCAL_E2E.md). To run JNI instrumentation on an attached device, use `./gradlew :clairveil:connectedDebugAndroidTest`. Live suite reports are kept separate from ordinary JVM test results. To inspect the published AAR and source JAR, see [distribution](DISTRIBUTION_AND_R8.md).

The [restore workload](../clairveil/src/sharedTest/java/io/clairveil/storage/NoteRestoreWorkloadTest.kt) measures SDK decoding, not app or RPC latency. The [helper tests](../clairveil/src/test/java/io/clairveil/wallet/PointHelperWithdrawalTest.kt) distinguish targeted reads from full scans; [legacy journal coverage](../clairveil/src/test/java/io/clairveil/wallet/ProjectedWithdrawalTest.kt) covers the fallback. To time real blocks and proof generation separately, run the [opt-in local withdrawal test](../clairveil/src/test/java/io/clairveil/e2e/CosmosV2LiveHelperWithdrawalTest.kt).

## Deployment checks

Before enabling spending, test your production storage against interrupted commits and your signer against the target network. A committed-height HTTP response is not a light-client proof. Verify the deployed circuits and trusted setup independently, and treat the prover as a recipient of private data.
