# 기기에서 증명 검증하기

[English](NATIVE_PROOF_VERIFICATION.md) · [증명 서버 규격](V2_PROVER_KR.md)

`AuditFieldProofSession`은 `GnarkAuditProofVerifier`로 기기에서 BN254 Groth16 증명을 확인합니다.
검증기가 받는 것은 증명·공개 입력·미리 확인한 검증키입니다. 지갑 키나 비공개 입력은 받지 않습니다.

## 입력과 오류

| 입력 | 허용 형식 |
| --- | --- |
| 회로 | 설정한 V2 회로 집합의 입금·출금·송금·일괄 송금 |
| 검증키 | gnark 정규 압축 형식, 공개 입력용 G1 계수 24개, 1,068바이트 |
| 공개 입력 | 공개 필드 23개, 비공개 필드 0개. 헤더 포함 748바이트 |
| 증명 | 커밋먼트 확장이 없는 164바이트 BN254 Groth16 정규 형식 |

AAR에 포함되지 않은 배포용 매니페스트와 검증키는 `AuditVerifierArtifacts`로 제공합니다.
세션은 키와 공개 입력 규격을 신뢰하는 회로 식별값과 대조하고, 준비한 거래에서 공개 입력을 계산합니다.

유효하지 않은 증명은 `INVALID_PROVER_RESPONSE`입니다. 네이티브 검증기를 불러올 수 없으면
`UNSUPPORTED_OPERATION`으로 실패하며 원격 검증기로 대체하지 않습니다. 이미 페어링을 시작했어도
취소한 호출의 결과는 반환하지 않습니다.

## 빌드와 테스트

AAR은 Android API 23 이상에서 arm64-v8a, armeabi-v7a, x86_64, x86용
`libclairveil_audit_verifier.so`를 제공합니다. AAR을 사용할 때는 Go나 NDK가 필요 없습니다.
[설치와 R8 설정](DISTRIBUTION_AND_R8_KR.md)과
[개발용 증명 벡터](../clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json)를 참고하세요.

증명이 유효하더라도 신뢰 설정의 안전성, 노드의 상태, 증명 서버의 비공개 입력 삭제 여부까지
확인할 수는 없습니다.
