# SDK 설치와 패키징

[English](DISTRIBUTION_AND_R8.md) · [지갑 연동 가이드](WALLET_API_KR.md)

Android 라이브러리 하나(`:clairveil`)에 지갑, Cosmos, EVM API가 들어 있습니다. 예제인 `:app`은 배포하지 않습니다. Maven으로 완성된 AAR을 받는 앱에는 Go나 Android NDK가 필요 없습니다.

## JitPack으로 설치하기

앱 프로젝트의 `settings.gradle.kts`에서 기존 `google()`과 `mavenCentral()`은 유지하고, 이 SDK만 JitPack에서 받도록 설정합니다.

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

앱 모듈의 `build.gradle.kts`에 아래 한 줄을 추가합니다. 토큰은 필요 없습니다.

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:v0.1.0")
```

## 소스에서 설치하기

1. SDK를 내려받은 저장소에서 JDK 17, Android SDK 36, NDK `27.0.12077973`, 호환되는 Go 도구를 준비합니다(네이티브 모듈 선언: `go 1.25.13`). 다음 명령은 **내 컴퓨터의** Maven 저장소에 라이브러리를 설치합니다.

```sh
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

2. 라이브러리를 사용할 프로젝트의 `settings.gradle.kts`에서 **이 모듈만** 로컬 Maven을 보게 설정합니다.

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal { content { includeModule("io.clairveil", "clairveil-android") } }
    }
}
```

3. 앱 모듈의 `dependencies`에 [라이브러리 빌드 설정](../clairveil/build.gradle.kts)에 적힌 Android 패키지 버전을 추가합니다. 이 체크아웃의 값은 다음과 같습니다.

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0")
```

SDK 저장소 안의 샘플 앱처럼 쓸 때는 `implementation(project(":clairveil"))`면 충분합니다. Maven을 쓰면서 `@aar`를 붙이거나 바이너리만 복사하지 마세요. Maven 메타데이터가 Bouncy Castle, Kotlin, 코루틴 의존성까지 가져옵니다. 로컬 Maven은 개발용이지 원격 배포나 재현 가능한 CI 설정이 아닙니다. `v0.6.1` 같은 프로토콜 버전과 Android 패키지 버전은 **별개**입니다.

## 배포물에 들어가는 것

| 포함 | 제외 |
| --- | --- |
| 지갑·체인 어댑터, 앱에 적용할 R8 규칙 | 샘플 앱, 지갑 키, 엔드포인트, 로컬 프로필 |
| arm64-v8a·armeabi-v7a·x86·x86_64용 네이티브 증명 검증기 | 증명 서버, 증명 생성 키, R1CS, 비공개 입력, 테스트 데이터 |
| `META-INF/clairveil-native` 아래 Clairveil 원본 고지와 네이티브 의존성 고지, 소스 JAR 안의 Go/C 코드와 라이선스 고지 | 운영용 비밀 연산 구현 |

R8은 라이브러리의 규칙을 읽습니다. JNI 진입점 이름은 보존하되 SDK 전체를 예외 처리하지 마세요. AAR 파일만 직접 쓰는 경우에는 [빌드 파일](../clairveil/build.gradle.kts)의 런타임 의존성도 직접 추가해야 합니다.

## 배포 전 확인

```sh
./gradlew :clairveil:testReleaseUnitTest :app:testDebugUnitTest
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:assembleRelease :clairveil:verifyReleaseNotices
```

`verifyAuditVerifierBinaries`는 ABI 네 개의 JNI 심벌과 16 KB ELF 정렬을 검사합니다. 16 KB 페이지 기기에서 실제로 실행한 결과와는 다릅니다. 기기별 검증 범위는 [네이티브 검증](NATIVE_PROOF_VERIFICATION_KR.md)과 [검증 결과](VALIDATION_SUMMARY_KR.md)를 참고하세요.
