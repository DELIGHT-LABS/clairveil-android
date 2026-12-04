# Test coverage

[한국어](VALIDATION_SUMMARY_KR.md)

| Suite | Coverage |
| --- | --- |
| [JVM tests](../clairveil/src/test/java/io/clairveil) | Note scanning and checkpoints, concurrent spends, approval and broadcast recovery, Cosmos transaction encoding and EVM receipts. |
| [Native verifier](NATIVE_PROOF_VERIFICATION.md) | Development proofs for all four operations; rejects changes to the public inputs, verification key or proof. |
| [Local Cosmos node and prover](COSMOS_V2_LOCAL_E2E.md) | Deposits, transfers, 16-input/32-output batches, withdrawals and recovery after a lost broadcast response. Sponsored withdrawals use a local signer. |
| Android packaging | JNI symbols and 16 KB ELF alignment on all four ABIs. Device execution is a separate instrumentation test. |

## Run the checks

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyChainNeutralAar :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

On a connected Android device, run `./gradlew :clairveil:connectedDebugAndroidTest`.
