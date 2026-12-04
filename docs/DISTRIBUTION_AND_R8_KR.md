# SDK 설치

[English](DISTRIBUTION_AND_R8.md) · [지갑 API](WALLET_API_KR.md)

## JitPack으로 설치하기

`settings.gradle.kts`에서 기존 의존성 저장소는 유지하고, 이 SDK만 JitPack에서 받도록 설정합니다.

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

앱 모듈에 의존성을 추가합니다.

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:0.2.0")
```

Kotlin, 코루틴, Bouncy Castle도 함께 받으려면 `@aar`를 붙이지 마세요.

## 소스에서 설치하기

JDK 17, Android SDK 36, NDK `27.0.12077973`, Go `1.25.13` 환경에서 실행합니다.

```sh
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

앱 프로젝트의 저장소에 `mavenLocal { content { includeModule("io.clairveil", "clairveil-android") } }`를 추가하고 `implementation("io.clairveil:clairveil-android:0.2.0")`을 사용하세요.

## 0.1.0에서 올릴 때

- 노트를 저장하는 앱은 예약과 미확정 거래 기록을 유지한 채 [스캔 체크포인트를 이전](WALLET_REFRESH_KR.md#기존-스캔-저장소-이전)하세요.
- `ClairveilV2Submitter`를 직접 구현했다면 전송 전에 `beforeBroadcast`를 호출하고, 거래가 블록에 포함되어 성공했는지 검증한 뒤 반환하세요.

## 패키지 구성

AAR에는 R8 규칙과 arm64-v8a, armeabi-v7a, x86, x86_64용 네이티브 증명 검증기가 들어 있습니다. 앱을 빌드할 때 Go나 NDK는 필요 없습니다. 거래를 제출하려면 증명 서버와 해당 네트워크의 공개 검증 파일을 설정하세요.
