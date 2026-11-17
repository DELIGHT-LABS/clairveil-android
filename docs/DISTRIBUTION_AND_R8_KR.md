# 배포와 R8

## Artifact

Android library 모듈 하나를 `io.clairveil:clairveil-android`로 배포합니다.
같은 AAR에 Cosmos/EVM adapter와 공통 wallet 흐름을 포함합니다.
[모듈 경계](MODULE_DESIGN_KR.md)로 추후 분리 가능성을 유지하되 지금 별도 artifact를 배포하지 않습니다.

Maven은 runtime 의존성을 전이적으로 해결합니다. 로컬 AAR만 쓰면
`org.bouncycastle:bcprov-jdk18on:1.78.1`과 `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0`도 필요합니다.
Wallet API가 Room·Hilt·체인 SDK·web3 의존성을 강제하지 않습니다.

## Native 검증기

AAR에 arm64-v8a, armeabi-v7a, x86_64, x86의 `libclairveil_audit_verifier.so`를 포함합니다.
AAR 사용자에게 Go·NDK는 필요 없습니다. SDK 소스 빌드에는 호환 Go, 설정한 Android NDK와 JNI header가 있는
JDK가 필요하며 macOS/Linux JVM 테스트도 같은 verifier를 host용으로 빌드합니다.

`verifyAuditVerifierBinaries`는 ABI마다 JNI export와 16 KB ELF LOAD 정렬을 확인합니다.
이 구조 검사가 16 KB-page 기기에서 실제 실행했다는 의미는 아닙니다.
[Native proof 검증](NATIVE_PROOF_VERIFICATION_KR.md)에서 버전·입력 규격·라이선스·한계를 확인하세요.

Source JAR에는 Go/C 소스·go.mod/go.sum·출처를 포함하고 AAR에는
`META-INF/clairveil-native` 아래 의존성/runtime 라이선스를 포함합니다.
테스트·현재/역사적 conformance fixture·full witness·R1CS·proving key는 릴리스 산출물에서 제외합니다.
검증기는 공개 데이터만 처리하며 향후 비밀 메모리 kernel이 아닙니다.

## 축소

Consumer rule은 signature/annotation metadata와 native member/class 이름을 보존합니다.
Native 이름 rule을 제거하거나 SDK 전체를 blanket keep하지 않습니다.
DTO를 reflection으로 발견하는 대신 명시적 계약을 사용합니다.
단위 테스트나 비축소 AAR 빌드만으로 minified 기기 실행까지 검증했다고 판단하지 않습니다.

## 빌드와 배포

```sh
./gradlew :clairveil:ktlintCheck :clairveil:lintDebug
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:assembleRelease :clairveil:releaseSourcesJar
./gradlew :clairveil:publishReleasePublicationToMavenLocal
```

Publication은 일반 테스트에 포함하지 않는 별도 명시적 작업입니다.
V1 privacy API 제거로 source/binary 호환성이 깨지므로 배포·마이그레이션에 반영해야 합니다.
패키징 성공만으로 운영 setup·검토된 native 비밀 backend·실제 chain E2E·EVM V2 배포 완료를 선언하지 않습니다.
