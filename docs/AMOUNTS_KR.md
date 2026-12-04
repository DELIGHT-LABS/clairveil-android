# 금액

[English](AMOUNTS.md)

## 잔액과 증명 금액

`BaseUnits`는 0 이상이고 상한이 없는 `BigInteger`입니다. 지갑 잔액, 공개 계정 잔액,
여러 거래의 합계에 사용합니다. 각각 `M`인 노트 두 개의 잔액은 `2M`일 수 있습니다.

`Amount128`은 개별 노트·공개 데이터의 금액과 증명 하나의 입력·출력 합계에 적용합니다.
상한은 `M = 340282366920938463463374607431768211455` (`2^128 - 1`)입니다.
입금과 보조·패딩 노트는 0이어도 되지만, 출금은 양수여야 합니다.

```kotlin
val noteAmount = Amount128.parse("18446744073709551616")
val plaintextAmount = noteAmount.toBytes16()
val publicAmount = noteAmount.toBytes32()
val baseUnits = noteAmount.toBaseUnits()
val operationTotal = Amount128.sum(listOf(baseUnits, BaseUnits.ZERO))
val walletTotal = baseUnits + baseUnits // 지갑 합계이며 한 증명의 합계가 아님.
```

입력 합계와 출력 합계를 각각 검사합니다. `[M, 1] -> [M, 1]`은 범위를 넘고,
`[M-1, 1] -> [M, 0]`은 범위에 맞습니다. 여러 독립 증명을 묶은 합계에는 이 상한을 적용하지
않습니다. 자동 선택이 모든 조합을 탐색하지는 않으므로 앱이 입력 계획을 직접 지정할 수 있습니다.

## 문자열과 바이너리 인코딩

`Amount128.parse`는 ASCII 숫자만 허용합니다. 부호, 선행 0(`0` 자체 제외), 공백, 소수점과
지수 표기는 쓸 수 없습니다. 화면의 표시 단위를 `BaseUnits`로 정확히 변환하려면
`ClairveilAmountParser`를 사용하세요.

`toBytes16`/`fromBytes16`은 부호 없는 빅엔디언 16바이트를 사용합니다. `PublicAmount`의
32바이트 형식은 0인 16바이트 뒤에 금액이 붙습니다. `fromBytes32`는 앞의 16바이트 중 하나라도
0이 아니면 거부합니다. 잘못된 금액은 `INVALID_AMOUNT`, 길이 오류는 `INVALID_BYTES`입니다.

[거래 규격](V2_TRANSACTIONS_KR.md)과 [노트 형식](V2_NOTES_AUDIT_DISCLOSURE_KR.md)도 참고하세요.
