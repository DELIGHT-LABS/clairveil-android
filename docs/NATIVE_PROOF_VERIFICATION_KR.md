# 기기에서 증명 검증하기

[English](NATIVE_PROOF_VERIFICATION.md) · [증명 서버 규격](V2_PROVER_KR.md)

`AuditFieldProofSession`은 `GnarkAuditProofVerifier`로 기기에서 BN254 Groth16 증명을 검증합니다. 증명 서버는 비공개 입력으로 증명을 **생성**하고, 기기의 검증기는 공개 입력과 미리 확인한 검증키로 그 증명을 **검사**합니다. 지갑 키·복호화한 노트·비공개 증명 입력은 검증기에 전달하지 않습니다.

## 입력과 오류

| 입력 | 허용 형식 |
| --- | --- |
| 회로 | 설정한 V2 회로 집합의 입금·출금·송금·일괄 송금 |
| 검증키 | gnark 정규 압축 형식, 공개 입력용 G1 계수 24개, 1,068바이트 |
| 공개 입력 | 공개 필드 23개, 비공개 필드 0개. 헤더 포함 748바이트 |
| 증명 | 커밋먼트 확장이 없는 164바이트 BN254 Groth16 정규 형식 |

manifest와 검증키는 AAR에 들어 있지 않습니다. `AuditVerifierArtifacts`로 제공하세요. 세션은 신뢰할 수 있는 별도 경로로 확인한 회로 식별값과 키·공개 입력 규격을 대조합니다. 준비한 거래에서 직접 공개 입력을 계산하고, 증명 검증 후에도 네트워크와 키가 유효한지 다시 확인합니다. 다른 키로 검증되는 증명은 해당 거래를 승인하는 근거가 아닙니다.

유효하지 않은 증명은 `INVALID_PROVER_RESPONSE`로 처리합니다. 네이티브 검증기를 불러올 수 없으면 지원하지 않는 연산으로 실패하며, 원격 검증기로 대체하지 않습니다. 네이티브 코드는 크기·필드와 곡선점의 정규 인코딩·부분군 소속·페어링 방정식을 검사합니다. `Dispatchers.Default`에서 최대 두 작업이 동시에 실행됩니다. 실행 중인 페어링을 중단할 수는 없지만, 취소한 호출이 성공을 반환하지는 않습니다.

## 빌드와 테스트

AAR에 최소 Android API 23 기준으로 arm64-v8a, armeabi-v7a, x86_64, x86용 `libclairveil_audit_verifier.so`가 포함됩니다. Go와 NDK는 SDK 소스를 빌드할 때만 필요합니다. 도구 버전과 R8 규칙은 [설치와 패키징](DISTRIBUTION_AND_R8_KR.md)에 있습니다. [네이티브 모듈](../clairveil/native/auditverifier)은 Clairveil v0.6.1에 맞춰 gnark v0.14.0 및 gnark-crypto v0.19.2를 사용합니다. Go 실행 파일은 `CLAIRVEIL_GO`로 지정합니다.

```sh
./gradlew :clairveil:testDebugUnitTest --tests io.clairveil.prover.v2.GnarkAuditProofVerifierTest
./gradlew :clairveil:connectedDebugAndroidTest
./gradlew :clairveil:verifyAuditVerifierBinaries
```

[개발용 기준값](../clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json)에는 네 회로의 유효한 증명과 `2^64` 금액 사례가 있습니다. 테스트는 바꿔치기한 공개 입력, 다른 검증키, 무관한 곡선점, 잘못된 프레임도 거부하는지 확인합니다. 기준값을 다시 만들려면 `JvmAuditWitnessBuilderTest` 실행 후 `bash tools/generate-real-proof-fixture.sh /path/to/clairveil`을 실행하세요. 기준값은 AAR에 포함되지 않습니다.

증명 검증만으로 신뢰 설정의 안전성, 노드의 정직성, 증명 서버가 비공개 입력을 삭제했는지까지 확인할 수는 없습니다. 의존성을 바꾸면 배포된 회로와 대조하세요. 기기 테스트·바이너리 정렬 검사·실제 거래 테스트의 구분은 [검증 범위](VALIDATION_SUMMARY_KR.md)를 참고하세요.
