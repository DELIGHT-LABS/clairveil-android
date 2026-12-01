# 검증한 범위

[English](VALIDATION_SUMMARY.md) · [Cosmos 로컬 테스트 실행](COSMOS_V2_LOCAL_E2E_KR.md)

기준은 Clairveil **v0.6.1**(`fad307abddd0daa1c880f2e423668f5c58a0e578`), 감사 규격 Suite 2입니다. 단위 테스트 통과, 로컬 체인의 거래 확정, 운영 환경 검증은 서로 같은 결과가 아닙니다.

| 검사 | 확인하는 내용 |
| --- | --- |
| [JVM 테스트](../clairveil/src/test/java/io/clairveil) | 금액 범위, 노트·선택적 공개 포맷, 스캔 위치 저장, 불확실한 노트 사용 차단, 예약의 원자성, 거래 계획, 승인·취소·응답 유실 복구를 확인합니다. Cosmos 전송 바이트는 Go 기준 데이터와 대조하고, EVM은 배포 설정·시뮬레이션·원금·서명자·영수증 검사를 테스트합니다. |
| [실제 증명 데이터](NATIVE_PROOF_VERIFICATION_KR.md) | 내장 검증기가 개발용 회로로 만든 네 종류의 증명을 받아들이고, 공개 입력·검증키·증명이 달라지면 거절하는지 봅니다. 인코딩 테스트용 합성 데이터만으로는 입증할 수 없는 부분입니다. |
| [로컬 Cosmos 노드와 증명 서버](COSMOS_V2_LOCAL_E2E_KR.md) | 기록된 실행에서는 일반 지갑 흐름 12건, 최대 일괄 송금(입력 16·출력 32) 시나리오 3건, 복구 시나리오 2건으로 총 17건이 확정됐습니다. 응답 유실을 포함해 수수료, 스캔 잔액, 사용 표식, 선택적 공개 결과를 대조했습니다. 대납에는 별도 로컬 서명기를 썼지 릴레이 서버를 쓴 것은 아닙니다. |
| [샘플 앱](../app/README_KR.md) | 로컬 지갑과 저장소의 사용 예, 서명 없는 테스트넷 재현·시뮬레이션을 제공합니다. 호스트에서 설정을 점검한 것이 Android Keystore나 UI 테스트는 아니며, 시뮬레이션은 실제 전송이 아닙니다. |
| Android 패키징 | 네 가지 ABI를 빌드하고 JNI 심벌과 16 KB ELF 정렬을 검사합니다. API 36 arm64, 4 KB 페이지 환경에서 계측 테스트를 수행한 기록이 있습니다. 축소 APK가 빌드됐다는 사실은 축소 앱이나 16 KB 페이지 기기에서 실행됐다는 뜻은 아닙니다. |

[과거 V1 테스트 데이터](../clairveil/src/test/resources/conformance/history/v1)는 이전 형식의 기록이며 현재 SDK의 V1 지원을 뜻하지 않습니다.

## 직접 확인하기

노드 없이 다음 검사를 실행할 수 있습니다. 처음 빌드할 때는 Gradle 의존성 다운로드에 네트워크가 필요할 수 있습니다.

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

**실제 체인 거래**는 [노드·증명 서버 실행 절차](COSMOS_V2_LOCAL_E2E_KR.md)를 따르세요. 연결한 기기에서 JNI 계측 테스트를 하려면 `./gradlew :clairveil:connectedDebugAndroidTest`를 사용합니다. 실제 노드 테스트는 JVM 단위 테스트와 다른 위치에 결과를 남깁니다. AAR과 소스 JAR 검사 방법은 [배포 문서](DISTRIBUTION_AND_R8_KR.md)에 있습니다.

## 검증 결과로 보장하지 않는 것

독립 암호 감사, 운영용 증명 설정, 실행 시간이 비밀값에 의존하지 않는 JVM 비밀 연산, 운영 릴레이 서비스까지 보장하지 않습니다. 기기에서 증명을 검증해도 서버에 보낸 비공개 입력은 회수할 수 없습니다. 같은 블록 높이에서 응답을 대조하는 것은 라이트 클라이언트 검증이 아닙니다. 메모리 저장소 테스트로는 앱 DB의 장애 복구를 보장하지 않으므로 실제 저장소와 대상 네트워크를 별도로 테스트하세요.
