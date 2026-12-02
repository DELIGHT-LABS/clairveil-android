# Install and package the SDK

[한국어](DISTRIBUTION_AND_R8_KR.md) · [Wallet guide](WALLET_API.md)

One Android library (`:clairveil`) contains the wallet, Cosmos and EVM APIs. The example `:app` is not published. When consuming the AAR through Maven, the app needs neither Go nor the Android NDK.

## Install from JitPack

In the consuming project's `settings.gradle.kts`, keep `google()` and `mavenCentral()` and restrict JitPack to this SDK:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        exclusiveContent {
            forRepository { maven { url = uri("https://jitpack.io") } }
            filter { includeModule("com.github.DELIGHT-LABS", "clairveil-android") }
        }
    }
}
```

Add one line to the app module's `build.gradle.kts`. No token is required.

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:v0.1.0")
```

## Install from a checkout

1. In the SDK checkout, use JDK 17, Android SDK 36, NDK `27.0.12077973` and a compatible Go toolchain (the native module declares `go 1.25.13`). Install the library into your **local** Maven repository:

```sh
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

2. In the consuming project's `settings.gradle.kts`, add the local repository **for this module only**:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal { content { includeModule("io.clairveil", "clairveil-android") } }
    }
}
```

3. In the consuming module's `dependencies`, use the Android package version in [the library build](../clairveil/build.gradle.kts). This checkout declares:

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0")
```

Inside the SDK repository use `implementation(project(":clairveil"))` instead. Do not use `@aar` or copy the binary when Maven metadata is available: the metadata supplies Bouncy Castle, Kotlin and coroutines. Local Maven is for development, not a remote release or a reproducible CI dependency. A protocol version such as `v0.6.1` is **not** an Android package coordinate.

## What ships

| Included | Not included |
| --- | --- |
| Wallet and chain adapters; consumer R8 rules | Sample app, wallet keys, endpoints or local profiles |
| Native public-proof verifier for arm64-v8a, armeabi-v7a, x86 and x86_64 | Prover server, proving keys, R1CS, witnesses or test fixtures |
| Upstream Clairveil attribution and native dependency notices in `META-INF/clairveil-native`; Go/C sources and license notices in the sources JAR | A production secret-handling backend |

R8 consumes the library's rules. Keep the JNI entry-point names; do not add a blanket rule for every SDK class. Raw AAR users must provide the runtime dependencies from [the build file](../clairveil/build.gradle.kts) themselves.

## Maintainer checks

```sh
./gradlew :clairveil:testReleaseUnitTest :app:testDebugUnitTest
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:assembleRelease :clairveil:verifyReleaseNotices
```

`verifyAuditVerifierBinaries` checks the JNI export and 16 KB ELF alignment for all four ABIs. It is not a test on a 16 KB-page device. See [native verification](NATIVE_PROOF_VERIFICATION.md) and [validation scope](VALIDATION_SUMMARY.md) for device-specific coverage.
