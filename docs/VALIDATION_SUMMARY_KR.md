# 테스트 범위

[English](VALIDATION_SUMMARY.md) · [Cosmos 로컬 테스트 실행](COSMOS_V2_LOCAL_E2E_KR.md)

기준은 Clairveil **v0.6.1**(`fad307abddd0daa1c880f2e423668f5c58a0e578`), 감사 규격 Suite 2입니다. 단위 테스트 통과, 로컬 체인의 거래 확정, 운영 환경 검증은 서로 같은 결과가 아닙니다.

| 검사 | 확인하는 내용 |
| --- | --- |
| [JVM 테스트](../clairveil/src/test/java/io/clairveil) | 금액 범위, 노트·선택적 공개 포맷, 스캔 위치 저장, 불확실한 노트 사용 차단, 예약의 원자성, 거래 계획, 승인·취소·응답 유실 복구를 확인합니다. Cosmos 전송 바이트는 Go 기준 데이터와 대조하고, EVM은 배포 설정·시뮬레이션·원금·서명자·영수증을 검사합니다. SDK의 영수증 복구는 샘플 체인과 다른 호출·이벤트 형식으로 검증합니다. 각 체인 연동은 자체 ABI를 독립 기준값과 대조합니다. |
| [실제 증명 데이터](NATIVE_PROOF_VERIFICATION_KR.md) | 내장 검증기가 개발용 회로로 만든 네 종류의 증명을 받아들이고, 공개 입력·검증키·증명이 달라지면 거절하는지 봅니다. 인코딩 테스트용 합성 데이터만으로는 입증할 수 없는 부분입니다. |
| [로컬 Cosmos 노드와 증명 서버](COSMOS_V2_LOCAL_E2E_KR.md) | 입금, 스캔, 송금, 16입력·32출력 일괄 송금, 출금, 전송 응답 유실 후 복구를 실행합니다. 수수료·잔액·노트 사용 여부·선택적 공개를 확인합니다. 최종 대납 출금에는 릴레이 서버 대신 별도의 로컬 서명기를 사용합니다. |
| [샘플 앱](../app/README_KR.md) | 로컬 지갑과 저장소 예제를 제공합니다. 테스트넷에서는 본인 프로필로 새 입금을 시뮬레이션하며, 거래를 전송하지 않습니다. |
| Android 패키징·기기 | 네 네이티브 ABI의 JNI 심벌과 16 KB ELF 정렬을 검사합니다. 기기 테스트는 네이티브 검증기를 실행합니다. R8 빌드나 정렬 검사만으로는 축소된 앱이나 16 KB 페이지 기기에서의 실행을 확인할 수 없습니다. |

## 직접 확인하기

노드 없이 다음 검사를 실행할 수 있습니다. 처음 빌드할 때는 Gradle 의존성 다운로드에 네트워크가 필요할 수 있습니다.

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyChainNeutralAar :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

**실제 체인 거래**는 [노드·증명 서버 실행 절차](COSMOS_V2_LOCAL_E2E_KR.md)를 따르세요. 연결한 기기에서 JNI 계측 테스트를 하려면 `./gradlew :clairveil:connectedDebugAndroidTest`를 사용합니다. 실제 노드 테스트는 JVM 단위 테스트와 다른 위치에 결과를 남깁니다. AAR과 소스 JAR 검사 방법은 [배포 문서](DISTRIBUTION_AND_R8_KR.md)에 있습니다.

[복원 측정 코드](../clairveil/src/sharedTest/java/io/clairveil/storage/NoteRestoreWorkloadTest.kt)는 앱이나 RPC 지연이 아닌 SDK 디코딩을 측정합니다. [준비 거래 테스트](../clairveil/src/test/java/io/clairveil/wallet/PointHelperWithdrawalTest.kt)는 해당 노트만 조회하는 경로를, [이전 저널 테스트](../clairveil/src/test/java/io/clairveil/wallet/ProjectedWithdrawalTest.kt)는 스캔이 필요한 경로를 확인합니다. 블록 대기와 증명 생성 시간을 따로 재려면 [로컬 출금 테스트](../clairveil/src/test/java/io/clairveil/e2e/CosmosV2LiveHelperWithdrawalTest.kt)를 실행하세요.

## 배포 환경에서 확인할 사항

거래 기능을 활성화하기 전에 운영 저장소가 쓰기 중단 후 복구되는지, 실제 서명기가 대상 네트워크에서 동작하는지 확인하세요. 같은 블록 높이의 HTTP 응답은 라이트 클라이언트 증명이 아닙니다. 배포된 회로와 신뢰 설정은 별도로 확인하고, 증명 서버는 비공개 입력을 받는 주체로 다루세요.
