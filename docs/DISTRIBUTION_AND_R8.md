# Distribution and R8

## Artifact

Publish one Android library module as `io.clairveil:clairveil-android`.
Both Cosmos/EVM adapters and the shared wallet workflow are in the same AAR.
[Module boundaries](MODULE_DESIGN.md) preserve future extraction without publishing extra artifacts now.

Maven resolves runtime dependencies transitively. Local AAR consumers must additionally provide
`org.bouncycastle:bcprov-jdk18on:1.78.1` and `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0`.
No Room, Hilt, chain SDK or web3 dependency is imposed by the wallet API.

## Native Verifier

The AAR includes `libclairveil_audit_verifier.so` for arm64-v8a, armeabi-v7a, x86_64 and x86.
AAR consumers do not need Go or NDK. SDK source builds require a compatible Go toolchain, the configured
Android NDK and a JDK with JNI headers; host JVM tests build the same verifier for macOS/Linux.

`verifyAuditVerifierBinaries` checks the JNI export and 16 KB ELF LOAD alignment for every ABI.
This structural check is not execution on a 16 KB-page device.
See [native proof verification](NATIVE_PROOF_VERIFICATION.md) for pins, supported frames, notices and limitations.

Go/C sources, go.mod/go.sum and attribution are included in the source JAR.
AAR resources include third-party/runtime licenses under `META-INF/clairveil-native`.
Tests, conformance/history fixtures, full witnesses, R1CS and proving keys are excluded from release artifacts.
The native verifier handles public data only; it is not the future secret-memory kernel.

## Shrinking

Consumer rules preserve signature/annotation metadata and native member/class names.
Do not remove the native-name rules or add a blanket keep for all SDK classes.
The library uses explicit contracts, not reflection-based DTO discovery.
No minified-device runtime claim follows from ordinary unit tests or a non-minified AAR build.

## Build and Publish

```sh
./gradlew :clairveil:ktlintCheck :clairveil:lintDebug
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:assembleRelease :clairveil:releaseSourcesJar
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

Publication is a separate deliberate action, not part of a normal test run.
The V1 privacy API removal is source/binary-breaking; publish and migrate accordingly.
Do not advertise production setup, a reviewed native secret backend, live chain E2E or a deployed EVM V2 ABI
based only on these packaging tasks.
