# Amounts

[한국어](AMOUNTS_KR.md)

## Accounting And Proof Amounts

`BaseUnits` is a non-negative `BigInteger` with no upper bound. Use it for wallet and transparent
balances and totals across transactions. Two valid notes of `M` can make a balance of `2M`.

`Amount128` bounds each note or disclosure amount and each proof's input and output totals at
`M = 340282366920938463463374607431768211455` (`2^128 - 1`). Deposits and helper or padding notes
may be zero; withdrawals must be positive.

```kotlin
val noteAmount = Amount128.parse("18446744073709551616")
val plaintextAmount = noteAmount.toBytes16()
val publicAmount = noteAmount.toBytes32()
val baseUnits = noteAmount.toBaseUnits()
val operationTotal = Amount128.sum(listOf(baseUnits, BaseUnits.ZERO))
val walletTotal = baseUnits + baseUnits // Unbounded accounting, not one proof.
```

The input and output totals are checked separately: `[M, 1] -> [M, 1]` exceeds the limit;
`[M-1, 1] -> [M, 0]` fits. A batch of independent proofs has no shared `Amount128` total.
Automatic selection is not exhaustive; the host can supply a valid input plan.

## Decimal And Binary Encoding

`Amount128.parse` accepts only ASCII digits: no sign, leading zero (except `0`), whitespace,
fraction or exponent. Use `ClairveilAmountParser` for exact conversion from display units to `BaseUnits`.

`toBytes16`/`fromBytes16` use exactly 16 unsigned big-endian bytes. The 32-byte form encodes
`PublicAmount`: 16 zero bytes followed by the amount. `fromBytes32` rejects nonzero upper bytes.
An invalid amount reports `INVALID_AMOUNT`; a wrong binary width reports `INVALID_BYTES`.

See [transactions](V2_TRANSACTIONS.md) and the [note format](V2_NOTES_AUDIT_DISCLOSURE.md).
