# Install the SDK

[한국어](DISTRIBUTION_AND_R8_KR.md) · [Wallet API](WALLET_API.md)

## Install from JitPack

In `settings.gradle.kts`, use JitPack for the SDK and keep your existing dependency repositories:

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

In the app module:

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:0.3.0")
```

Maven resolves Kotlin, coroutines, Bouncy Castle and OkHttp. Leave off `@aar` so those dependencies are included.

## Install from a checkout

With JDK 17, Android SDK 36, NDK `27.0.12077973`, Go `1.25.13` and Python 3, run:

```sh
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

Add `mavenLocal { content { includeModule("io.clairveil", "clairveil-android") } }` to the consuming project's repositories and use `implementation("io.clairveil:clairveil-android:0.3.0")`.

## Upgrading from 0.2.0

Remote proving remains available. Preparation planning no longer defaults to six steps; pass `maxSteps = 6` if your app relies on that limit.

## Upgrading from 0.1.0

- If you persist notes, [migrate the scan checkpoint](WALLET_REFRESH.md#upgrading-persisted-scans) without dropping reservations or unresolved submissions.
- Custom `ClairveilV2Submitter` implementations must call `beforeBroadcast` before sending, and return only after verifying successful inclusion.

## Packaging

The locally built AAR includes R8 rules and the native prover and verifier for arm64-v8a, armeabi-v7a, x86 and x86_64. It ships no circuit files. Existing HTTP integrations need no changes; [on-device proving](V2_PROVER.md) additionally needs the selected circuits' R1CS and proving keys. Consumers do not need Go or the NDK.
