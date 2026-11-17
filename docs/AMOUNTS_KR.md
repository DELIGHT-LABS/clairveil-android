# 금액

## 잔액과 증명 금액

`BaseUnits`는 상한이 없는 비음수 `BigInteger` 회계 값입니다. 지갑 잔액, 공개 계정 잔액,
누적 입출금, 여러 거래에 걸친 합계에 사용합니다. 여기에 uint128 상한을 적용하지 않습니다.
각각 `M`인 유효한 노트 두 개를 가진 지갑의 잔액은 `2M`일 수 있습니다.

`Amount128`은 개별 노트/공개 데이터 금액 또는 한 증명의 입력/출력 합계를 표현합니다.
상한은 `M = 340282366920938463463374607431768211455` (`2^128 - 1`)입니다.
기존 공개 모델의 `BaseUnits` 속성을 바꾸지 않고 노트, 전송, 배치, 준비된 payload 경계에서 검증합니다.
입금과 보조/패딩 노트는 0을 허용하지만 출금은 양수여야 합니다.

```kotlin
val noteAmount = Amount128.parse("18446744073709551616")
val plaintextAmount = noteAmount.toBytes16()
val publicAmount = noteAmount.toBytes32()
val baseUnits = noteAmount.toBaseUnits()
val operationTotal = Amount128.sum(listOf(baseUnits, BaseUnits.ZERO))
val walletTotal = baseUnits + baseUnits // 지갑 합계이며 한 증명의 합계가 아님.
```

금액 보존 여부와 별개로 한 증명의 입력/출력 합계를 각각 검사합니다.
`[M, 1] -> [M, 1]`은 거부하고 `[M-1, 1] -> [M, 0]`은 금액 범위를 만족합니다.
독립된 증명 여러 개를 묶는 외부 batch 전체에 한 증명의 상한을 적용하지 않습니다.
입력 선택기는 상한을 넘는 쌍을 제외합니다. 배치 선택기는 충분한 단일 노트를 먼저 찾고,
오름차순/내림차순 선택을 시도하되 모든 부분집합을 탐색하지는 않습니다. 자동 선택이 실패하면
앱은 유효한 입력 계획을 직접 제공할 수 있습니다.

## 문자열과 바이너리 인코딩

프로토콜 금액 문자열은 ASCII 숫자만 허용합니다. 부호, 선행 0(`0` 자체는 허용), 공백,
소수점, 지수 표기는 거부합니다. `Amount128.parse`는 이를 임의로 정규화하지 않습니다.
화면 입력 파싱은 별개입니다. `ClairveilAmountParser`는 표시 단위를 정밀도 손실 없이 변환해
상한 없는 `BaseUnits`를 반환하고, 노트/거래 경계에서 필요한 상한을 검사합니다.

`toBytes16`/`fromBytes16`은 정확히 16바이트 unsigned BE를 사용합니다.
`toBytes32`는 앞의 16바이트가 0이고 뒤의 16바이트에 금액이 들어갑니다.
`fromBytes32`는 상위 바이트가 하나라도 0이 아니면 거부하며 잘라내거나 곡선 field로 나머지 연산하지
않습니다. 이는 `PublicAmount` 인코딩만 제공하며 전체 PI23 생성은 아닙니다.
Expiry, epoch, sequence, index의 정수 폭은 변경하지 않습니다. 금액 오류는 `INVALID_AMOUNT`,
잘못된 바이너리 길이는 `INVALID_BYTES`로 보고합니다.

## 현재 범위

Note·Prover·거래는 V2 경로만 사용합니다. [노트·저장 codec](V2_NOTES_AUDIT_DISCLOSURE_KR.md)은
V1 절삭·fallback 없이 uint128을 지원합니다. [내장 검증](NATIVE_PROOF_VERIFICATION_KR.md)은 실제
`2^64` 금액 proof를 통과하며 [지갑 API](WALLET_API_KR.md)는 전체 잔액을 제한하지 않고 proof별 한계를 확인합니다.
운영 사용 전 호환 배포와 실제 E2E 증거가 필요합니다.

## 기준값 검증

`privacy_amount128_go_v0_6_1.json`은 정확한 `v0.6.1` 태그의 Go
`x/privacy/amount/amount.go`에서 생성했으며 commit과 SHA-256을 기록합니다.
상위 레포의 prover fixture가 아니라 Go에서 파생한 금액 기준값이며 증명 성공을 의미하지 않습니다.
경계값 8개, 산술 조합 64개, 비정규 문자열과 상위 field 바이트별 거부 결과를 담았습니다.
기존 역사적 fixture는 변경하지 않았습니다. 태그가 있는 상위 checkout으로 다시 생성할 수 있습니다.

```sh
bash tools/generate-amount128-fixture.sh /path/to/clairveil
```

생성기는 임시 모듈에서 해당 Go 구현의 테스트를 실행하고 JSON을 표준 출력에 내보냅니다.
상위 checkout은 수정하지 않습니다. AAR 사용자에게 Go는 필요 없지만 SDK 소스 테스트는 native verifier 빌드용 Go/NDK가 필요합니다.
Kotlin 테스트는 거래 합계 초과, 0 출금 거부, 노트 선택과 저장된 지갑 잔액 `2M`도 검증합니다.
