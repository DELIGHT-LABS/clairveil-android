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
implementation("com.github.DELIGHT-LABS:clairveil-android:0.2.0")
```

Maven resolves Kotlin, coroutines and Bouncy Castle. Leave off `@aar` so those dependencies are included.

## Install from a checkout

With JDK 17, Android SDK 36, NDK `27.0.12077973` and Go `1.25.13`, run:

```sh
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

Add `mavenLocal { content { includeModule("io.clairveil", "clairveil-android") } }` to the consuming project's repositories and use `implementation("io.clairveil:clairveil-android:0.2.0")`.

## Upgrading from 0.1.0

- If you persist notes, [migrate the scan checkpoint](WALLET_REFRESH.md#upgrading-persisted-scans) without dropping reservations or unresolved submissions.
- Custom `ClairveilV2Submitter` implementations must call `beforeBroadcast` before sending, and return only after verifying successful inclusion.

## Packaging

The AAR includes R8 rules and the native proof verifier for arm64-v8a, armeabi-v7a, x86 and x86_64. Consuming apps don't need Go or the NDK. To submit transactions, configure a prover and the network's public verification artifacts.
