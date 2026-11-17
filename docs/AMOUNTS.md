# Amounts

## Accounting And Proof Amounts

`BaseUnits` is an unbounded, non-negative `BigInteger` accounting value. Use it for wallet balances,
transparent balances, lifetime deposit/withdraw totals and totals spanning multiple transactions.
Do not cap these aggregates at uint128: two valid notes of `M` may form a wallet balance of `2M`.

`Amount128` represents one note/disclosure amount or one proof's input/output total, where
`M = 340282366920938463463374607431768211455` (`2^128 - 1`). Note, transfer, batch and prepared
payload boundaries validate that range without changing the existing public `BaseUnits` properties.
Deposits and helper/padding notes may be zero. Withdrawals must be strictly positive.

```kotlin
val noteAmount = Amount128.parse("18446744073709551616")
val plaintextAmount = noteAmount.toBytes16()
val publicAmount = noteAmount.toBytes32()
val baseUnits = noteAmount.toBaseUnits()
val operationTotal = Amount128.sum(listOf(baseUnits, BaseUnits.ZERO))
val walletTotal = baseUnits + baseUnits // Unbounded accounting, not one proof.
```

Single-proof input and output totals are checked separately, even if conservation holds:
`[M, 1] -> [M, 1]` is invalid; `[M-1, 1] -> [M, 0]` satisfies the amount limits.
An outer batch containing multiple independent proofs is not itself a single-proof amount total.
Input selection skips overflowing pairs. Batch selection tries a sufficient single note, then
bounded ascending/descending selections; it does not promise exhaustive subset selection. A host
can supply an explicit valid input plan when automatic selection finds no admissible subset.

## Decimal And Binary Encoding

Protocol decimal strings are ASCII digits with no sign, leading zero (except `0`), whitespace,
fraction or exponent. `Amount128.parse` rejects noncanonical strings rather than normalizing them.
Display parsing remains separate: `ClairveilAmountParser` converts display precision exactly and
returns unbounded `BaseUnits`; note/operation boundaries then apply the appropriate limit.

`toBytes16`/`fromBytes16` use exactly 16 unsigned big-endian bytes. `toBytes32` uses 16 leading zero
bytes followed by that amount. `fromBytes32` rejects any nonzero upper byte, rather than truncating
or reducing the value modulo the curve field. This encodes only `PublicAmount`, not the full PI23.
Expiry, epoch, sequence and index widths are unchanged. Invalid amounts report `INVALID_AMOUNT`;
wrong binary widths report `INVALID_BYTES`.

## Current Boundary

V2 is the only note/prover/transaction path. [Note and storage codecs](V2_NOTES_AUDIT_DISCLOSURE.md)
support uint128 without V1 truncation or fallback. [Native verification](NATIVE_PROOF_VERIFICATION.md)
passes actual `2^64`-amount proofs. [Wallet operations](WALLET_API.md) enforce per-proof limits without capping
whole-wallet accounting. Compatible deployment and live E2E evidence remain required for production use.

## Reference Validation

`privacy_amount128_go_v0_6_1.json` is generated from the exact tagged Go `x/privacy/amount/amount.go`
implementation, with its commit and SHA-256 recorded in the file. It is a Go-derived amount vector,
not an upstream prover fixture or a proving-success claim. It covers eight boundary values, 64
arithmetic pairs, invalid decimals and every upper field byte. Existing historical fixtures remain
unchanged. Regenerate deterministically with an upstream checkout containing the `v0.6.1` tag:

```sh
bash tools/generate-amount128-fixture.sh /path/to/clairveil
```

The generator tests the tagged Go implementation in a temporary module, leaves the upstream
checkout untouched and prints the fixture JSON to stdout. Go is not needed to run Android tests
or consume the AAR. Kotlin tests also cover operation overflow, zero-withdraw rejection, planning,
and a stored wallet balance of `2M`.
