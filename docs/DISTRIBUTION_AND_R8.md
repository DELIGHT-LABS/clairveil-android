# Distribution and R8

## Publishing Strategy

Initial release should publish one artifact:

```text
io.clairveil:clairveil-android
```

Consumers install:

```kotlin
dependencies {
    implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
}
```

Do not publish a BOM or separate module artifacts in the first release line. Keep internal package
boundaries strict so the project can split later if dependency size or consumer needs justify it.

## Internal Package Boundaries

The single artifact should contain:

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.evm
io.clairveil.storage
io.clairveil.conformance
```

Release priority:

```text
core:
  core
  prover
  cosmos
  storage interfaces/helpers
  conformance tests

EVM:
  evm
```

`io.clairveil.evm` ships in the single artifact and exposes the Clairveil EVM precompile adapter through
SDK interfaces rather than a mandatory web3 dependency.

## Gradle Publishing Shape

Use Android library publishing for the release variant:

```kotlin
android {
    namespace = "io.clairveil"

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}
```

Use `maven-publish` to publish the AAR:

```kotlin
publishing {
    publications {
        create<MavenPublication>("release") {
            groupId = "io.clairveil"
            artifactId = "clairveil-android"
            version = "0.1.0-alpha01"

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("Clairveil Android")
                description.set("Android SDK for Clairveil privacy features")
                url.set("https://github.com/DELIGHT-LABS/clairveil-android")
                licenses {
                    license {
                        name.set("Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("delight-labs")
                        name.set("DELIGHT LABS")
                    }
                }
                scm {
                    url.set("https://github.com/DELIGHT-LABS/clairveil-android")
                }
            }
        }
    }
}
```

Signing should be enabled for Central releases:

```kotlin
signing {
    sign(publishing.publications["release"])
}
```

## Dependency Discipline

Because all packages ship together, avoid heavy mandatory dependencies.

Good:

```text
public transport interfaces
default lightweight HTTP implementation
host-app injection points
Room only in optional integration code
EVM ABI behind adapter interfaces
```

Avoid:

```text
public APIs exposing Retrofit/Ktor/OkHttp concrete types
mandatory Room dependency
mandatory Compose UI dependency
mandatory web3j dependency before Clairveil EVM spec
core package importing chain-specific DTOs
```

If a dependency is convenient but not universally needed, prefer an adapter interface first. Add
separate artifacts only after real consumers need them.

## R8 Consumer Rules

The Android AAR should ship consumer rules:

```kotlin
android {
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}
```

Avoid broad rules like:

```proguard
-keep class io.clairveil.** { *; }
```

Use targeted keep rules.

Example:

```proguard
# Keep metadata used by kotlinx.serialization, Retrofit, or other optional adapters.
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,RuntimeInvisibleAnnotations
-keepattributes RuntimeVisibleParameterAnnotations,RuntimeInvisibleParameterAnnotations
-keepattributes AnnotationDefault

# TrustWallet wallet-core JNI, if used by a default signer implementation.
-keep class wallet.core.jni.** { *; }
-keep class wallet.core.java.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Retrofit interfaces, only if the single artifact contains Retrofit annotations.
-keepclassmembers,allowobfuscation interface io.clairveil.** {
    @retrofit2.http.* <methods>;
}
```

Keep rules should protect actual reflection/JNI/serialization boundaries, not the whole SDK.

## Serialization Safety

Never rely on Kotlin class names for protocol values.

Avoid:

```kotlin
payload::class.simpleName
```

Use explicit constants:

```kotlin
const val EVENT_SHIELDED_TRANSFER = "shielded_transfer"
const val MSG_TRANSFER_TYPE_URL = "/clairveil.privacy.v1.MsgTransfer"
const val PROVER_REQUEST_VERSION = "v1"
const val DISCLOSURE_PAYLOAD_VERSION = "v4"
```

For DTOs use explicit serialized names:

```kotlin
@Serializable
data class TransferProverRequest(
    @SerialName("version")
    val version: String,
    @SerialName("payload")
    val payload: TransferPayload,
)
```

## Minified Release Test

Every release should test a minified Android consumer with:

```kotlin
release {
    isMinifyEnabled = true
    proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
    )
}
```

Minimum release-minified checks:

```text
derive privacy material
encode shielded address
decode shielded address
build deposit note
build transfer prover payload
build withdraw prover payload
parse proof response
JSON encode/decode prover payload
scan/decrypt sample event
sign root message
load conformance fixtures
verify transfer payload hash
verify withdraw payload hash
verify disclosure digest
```

Run these checks against both debug and minified release variants. A library can pass unit tests and
still fail after R8 if serialization names, JNI classes, or reflection-driven adapters are not kept
correctly.

## Conformance Release Gate

Every published version should validate against the Clairveil fixture set:

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

The gate should fail on:

- root derivation mismatch.
- shielded address mismatch.
- transfer or withdraw payload hash mismatch.
- prover response version/payload hash mismatch.
- disclosure verification failure.
- accidental logging or serialization of unsupported protocol values.

For `io.clairveil.evm`, do not require Clairveil EVM-specific fixture success until Clairveil EVM publishes
final fixtures.

## Future Split

If the single artifact becomes too heavy, split later:

```text
io.clairveil:clairveil-core
io.clairveil:clairveil-prover-client
io.clairveil:clairveil-cosmos
io.clairveil:clairveil-evm
io.clairveil:clairveil-conformance-testkit
io.clairveil:clairveil-bom
```

Keep `io.clairveil:clairveil-android` as an umbrella artifact for compatibility.
