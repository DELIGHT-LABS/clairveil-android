# 테스트 범위

[English](VALIDATION_SUMMARY.md)

| 테스트 | 확인하는 내용 |
| --- | --- |
| [JVM 테스트](../clairveil/src/test/java/io/clairveil) | 노트 스캔과 체크포인트, 동시 지출, 승인·전송 결과 복구, Cosmos 거래 인코딩, EVM 영수증. |
| [네이티브 검증기](NATIVE_PROOF_VERIFICATION_KR.md) | 네 가지 거래 유형의 개발용 증명 검증. 공개 입력·검증키·증명이 바뀌면 거절합니다. |
| [로컬 Cosmos 노드와 증명 서버](COSMOS_V2_LOCAL_E2E_KR.md) | 입금, 송금, 16입력·32출력 일괄 송금, 출금, 전송 응답 유실 후 복구. 출금 대납은 별도 로컬 서명기로 테스트합니다. |
| Android 패키징 | 네 ABI의 JNI 심벌과 16 KB ELF 정렬. 실기기 동작은 별도 계측 테스트로 확인합니다. |

## 실행

```sh
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest :app:testReleaseUnitTest
./gradlew ktlintCheck :clairveil:lintDebug :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyChainNeutralAar :clairveil:verifyAuditVerifierBinaries :app:assembleRelease
node --test tools/test/private-output.test.cjs
```

실기기를 연결했다면 `./gradlew :clairveil:connectedDebugAndroidTest`를 실행하세요.
