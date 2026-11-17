# SDK 내장 Groth16 Proof 검증

## 범위

`prover.v2.gnark.GnarkAuditProofVerifier`가 실제 로컬 BN254 Groth16 검증을 수행합니다.
`AuditFieldProofSession`의 기본 구현이므로 일반 앱이 검증기를 직접 구현할 필요가 없습니다.
기존 `AuditProofVerifier` 교체 지점은 유지합니다.

Clairveil `v0.6.1` (`fad307abddd0daa1c880f2e423668f5c58a0e578`)과 동일한 gnark `v0.14.0`,
gnark-crypto `v0.19.2`의 BN254 backend를 호출합니다. Pairing 알고리즘을 새로 구현하거나 코드를
다운로드하지 않고 원격 검증·형식 검사만의 성공도 허용하지 않습니다.

**이것은 검증기이지 내장 Prover가 아닙니다.** Full witness로 proof를 생성하는 신뢰할 Prover는 계속
필요합니다. JNI에는 공개 VK, 공개 witness와 proof만 전달하며 seed·서명 키·full witness·노트 평문을
전달하지 않습니다. [향후 native 비밀 메모리 kernel](SECURE_MEMORY_FUTURE_WORK_KR.md)을 구현한
것도 아닙니다.

## 사용 방법

```kotlin
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = configuredWitnessProvider,
    snapshots = trustedSnapshotSource,
    artifacts = independentlyPinnedArtifacts
)
val verified = session.prove(prepared)
```

명시하려면 `verifier = GnarkAuditProofVerifier()`를 지정합니다. 다른 검증기를 주입하더라도 실제 로컬
검증을 해야 하며, 테스트용 항상-true 구현을 지갑에 넣으면 안 됩니다. 엔진을 로드하지 못하면 SDK의
unsupported-operation 오류로 실패하며 `VerifiedAuditProof`를 만들지 않습니다. 잘못된 proof는 false를
반환하고 session이 `INVALID_PROVER_RESPONSE`로 처리합니다.

Artifact 검사는 그대로 필요합니다. `AuditVerifierArtifacts`가 독립적인 신뢰 기준과 비교해 원본 manifest,
schema hash와 회로별 VK 체크섬을 확인합니다. Session은 그 VK와 로컬에서 계산한 PI23을 엔진에 넣고
검증 뒤에도 신선도를 재검사합니다. 저수준 `verify`는 전달된 키 아래의 수학적 유효성을 검사할 뿐,
체인의 신뢰할 키나 회로 identity를 알아내지 않습니다. AAR에 운영/테스트 VK를 내장하지 않습니다.
Upstream 개발 artifact 표시와 명시적인 개발 환경 opt-in도 유지합니다.

## Native 경계

소스는 [`clairveil/native/auditverifier`](../clairveil/native/auditverifier)에 있습니다.
검증 전용이며 Clairveil 노드, Cosmos SDK, EVM이나 특정 endpoint에 의존하지 않습니다.

| 입력 | 허용 규격 |
| --- | --- |
| Circuit | 고정된 V2 audit-field 회로 네 종류 |
| VK | 정규 compressed gnark VK, G1 공개 wire 계수 24개, 1068바이트 |
| Public witness | 공개 23개·비공개 0개, gnark header 포함 748바이트 |
| Proof | 정규 164바이트 BN254 Groth16 frame, commitment 확장 없음 |

gnark 역직렬화 전에 길이와 할당 개수를 검사합니다. Field는 정규 바이트만 허용하고 큰 값을 modulo로
줄이지 않습니다. 안전한 점·subgroup 디코딩과 재직렬화 일치를 확인하며 퇴화한 핵심 VK 점을 거부합니다.
최종 성공 여부는 실제 gnark Groth16 검증식으로 결정합니다. 제품 코드에서 `UnsafeReadFrom`이나
subgroup 검사 생략 옵션을 쓰지 않습니다.

JNI는 고정 길이 공개 버퍼 세 개를 복사하고, Go 실행 중 Java critical array를 고정하지 않습니다.
Go pointer를 Kotlin에 반환하거나 보관하지 않습니다. 검증은 `Dispatchers.Default`에서 실행하며 모든
검증기 인스턴스를 합쳐 동시 작업을 두 개로 제한하고 native 호출 전후에 취소를 검사합니다. 진행 중인
pairing 계산 자체를 즉시 중단하지는 못하지만 취소 후 성공 결과를 반환하지 않습니다. 키/proof cache나
비밀 메모리 보안 보장을 추가한 것은 아닙니다.

## 배포와 빌드

기존 단일 AAR에 `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`용
`libclairveil_audit_verifier.so`를 포함합니다. Android 컴파일 기준은 API 23이며 별도 모듈/Maven
artifact를 추가하지 않습니다. AAR를 사용하는 앱에는 Go나 NDK가 필요 없습니다.

SDK 자체를 빌드하는 개발자에게는 `go 1.25.13`과 호환되는 Go, 설정된 NDK `27.0.12077973`, JNI
header가 있는 JDK가 필요합니다. 검증에는 Go `1.26.4`와 JDK 21을 사용했습니다. macOS/Linux JVM
테스트도 Android와 같은 Go/C 소스를 빌드합니다. `CLAIRVEIL_GO`로 유지보수되는 Go 실행 파일을 선택할
수 있고 버전도 native build 입력으로 추적합니다. Native `go.mod`/`go.sum`으로 의존성을 고정하며 일반
테스트에 proof 재생성은 필요 없습니다. 최초 native 빌드에는 고정된 Go module 다운로드가 필요할 수 있습니다.

`buildAuditVerifierAndroid`는 네 ABI, `buildAuditVerifierHost`는 JVM 테스트용 엔진을 만듭니다.
`verifyAuditVerifierBinaries`로 각 ABI의 JNI export와 16 KB ELF LOAD 정렬을 검사합니다.
[Android 지침](https://developer.android.com/guide/practices/page-sizes)에 따라 linker 정렬을 명시합니다.
Consumer rule은 native 메서드와 클래스 이름을 보존합니다. Source JAR에 native 소스를 넣고 AAR의
`META-INF/clairveil-native`에 의존성/runtime 라이선스를 포함합니다. 테스트 fixture·full witness·R1CS·
proving key는 릴리스 산출물에 포함하지 않습니다.

## 실제 Proof 검증

`privacy_groth16_v2_go_v0_6_1.json`은 기존 형식 검사 전용 mock과 별도입니다.
정확한 upstream 회로와 새 개발 전용 setup으로 실제 proof를 생성·검증했습니다. 입력 witness는 Android
일반 노트 테스트에서 만들었으며 `2^64` 금액, 실제 commitment·서명과 합성 depth-32 tree를 사용합니다.
Batch는 16/32 용량 회로에 입력/출력 두 개씩을 활성화한 fixture입니다. 실제 체인 membership이나 운영용
setup을 검증한 결과는 아닙니다.

기본 session 재생 테스트를 위해 합성 full witness/preparation도 fixture에 포함합니다. 이 테스트 비밀은
공개 데이터 전용 verifier JNI에 전달하지 않으며 실제 지갑 데이터나 SDK 영속 저장 API가 아닙니다.
큰 R1CS/PK/VK 파일은 재생성 시 ignored build 디렉터리에만 기록합니다.

```sh
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.JvmAuditWitnessBuilderTest
bash tools/generate-real-proof-fixture.sh /path/to/clairveil
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.GnarkAuditProofVerifierTest
./gradlew :clairveil:connectedDebugAndroidTest
```

회로 네 종류의 실제 proof, 공개 입력 각각 23개 변조, 다른 회로 VK, 정상 곡선 위의 다른 proof/VK 점,
잘못된 개수/프레임, 형식만 맞는 infinity proof, 동시 호출과 취소를 검사합니다. 검증기를 주입하지 않은
기본 session도 실제 proof를 검증하고, 올바른 metadata를 반복하면서 다른 proof를 준 Prover는 거부합니다.
Go 테스트에는 prime subgroup 밖의 G2, 정규 field 한계, race 검사와 크기가 제한된 fuzzing도 포함합니다.

Android 16/API 36 arm64 환경에서 instrumentation 4개를 통과했습니다. 해당 환경은 4 KB page이며,
16 KB는 ELF 구조만 검사했고 16 KB runtime에서는 실행하지 않았습니다. 다른 ABI도 cross-compile과
바이너리 검사를 했지만 실기기 실행은 하지 않았습니다. 암호학·SDK 검증이지 실제 노드 거래나 전체 지갑
E2E 검증 결과는 아닙니다.

## 보안 범위

gnark 검증기를 재사용한 것이며 이번에 독립 보안 감사를 수행한 것은 아닙니다. Proof 검증만으로 회로
설계, trusted setup, 노드 진위, 감사 키 보관과 배포 호환성을 보장하지 않습니다. Full witness를 받은
Prover에 대한 비밀 노출을 되돌릴 수도 없습니다.

검증한 의존성 조합의 `internal/verifier`에 대해 symbol 수준 취약점 검사에서 도달 가능한 취약 함수는
발견되지 않았습니다. 데이터베이스에는 설치된 Go toolchain 등을 포함한 module/package 수준 advisory가
남아 있으므로 모든 의존성이 안전하다는 선언은 아닙니다. 운영 릴리스 전 upstream advisory를 검토하고
유지보수되는 Go toolchain을 사용해야 합니다. 의존성·직렬화 업그레이드는 체인 artifact와 검증해야 하며
임의로 다른 버전을 대체하면 안 됩니다.
