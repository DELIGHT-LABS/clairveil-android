# Distribution and R8 (KR)

## Publishing Strategy

초기 release는 하나의 artifact만 publish합니다.

```text
io.clairveil:clairveil-android
```

Consumer는 아래처럼 설치합니다.

```kotlin
dependencies {
    implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
}
```

첫 release line에서는 BOM이나 별도 module artifact를 publish하지 않습니다. 내부 package boundary를
엄격하게 유지해두면 dependency size나 consumer 요구가 생겼을 때 나중에 split할 수 있습니다.

## Internal Package Boundaries

Single artifact에는 아래 package가 들어갑니다.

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

`io.clairveil.evm`은 single artifact 안에 포함되며, mandatory web3 dependency가 아니라 SDK interface를
통해 Clairveil EVM precompile adapter를 노출합니다.

## Gradle Publishing Shape

Release variant에 Android library publishing을 사용합니다.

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

`maven-publish`로 AAR를 publish합니다.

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

Central release에는 signing을 활성화해야 합니다.

```kotlin
signing {
    sign(publishing.publications["release"])
}
```

## Dependency Discipline

모든 package가 함께 배포되므로 무거운 mandatory dependency를 피합니다.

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

편리하지만 모든 consumer가 필요로 하지 않는 dependency라면 먼저 adapter interface를 둡니다. 별도 artifact는
실제 consumer need가 생긴 뒤 추가합니다.

## R8 Consumer Rules

Android AAR는 consumer rule을 포함해야 합니다.

```kotlin
android {
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}
```

아래처럼 너무 넓은 rule은 피합니다.

```proguard
-keep class io.clairveil.** { *; }
```

대신 targeted keep rule을 사용합니다.

예시:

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

Keep rule은 전체 SDK가 아니라 실제 reflection/JNI/serialization boundary를 보호해야 합니다.

## Serialization Safety

Protocol value에 Kotlin class name을 의존하지 않습니다.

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

DTO에는 explicit serialized name을 사용합니다.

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

모든 release는 minified Android consumer를 테스트해야 합니다.

```kotlin
release {
    isMinifyEnabled = true
    proguardFiles(
        getDefaultProguardFile("proguard-android-optimize.txt"),
        "proguard-rules.pro",
    )
}
```

최소 release-minified check:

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

Debug와 minified release variant 모두에서 이 check를 실행합니다. 라이브러리가 unit test를 통과해도
serialization name, JNI class, reflection-driven adapter keep rule이 틀리면 R8 이후 실패할 수 있습니다.

## Conformance Release Gate

모든 published version은 Clairveil fixture set을 검증해야 합니다.

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

아래 경우 gate가 실패해야 합니다.

- root derivation mismatch.
- shielded address mismatch.
- transfer 또는 withdraw payload hash mismatch.
- prover response version/payload hash mismatch.
- disclosure verification failure.
- unsupported protocol value의 accidental logging 또는 serialization.

`io.clairveil.evm`은 Clairveil EVM final fixture가 publish되기 전까지 Clairveil EVM-specific fixture
success를 release gate로 요구하지 않습니다.

## Future Split

Single artifact가 너무 무거워지면 나중에 split합니다.

```text
io.clairveil:clairveil-core
io.clairveil:clairveil-prover-client
io.clairveil:clairveil-cosmos
io.clairveil:clairveil-evm
io.clairveil:clairveil-conformance-testkit
io.clairveil:clairveil-bom
```

Compatibility를 위해 `io.clairveil:clairveil-android`는 umbrella artifact로 유지합니다.
