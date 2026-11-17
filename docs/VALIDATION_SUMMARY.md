# Validation Summary

## Scope

The active execution target is Clairveil v0.6.1 V2 audit-field, pinned to
`fad307abddd0daa1c880f2e423668f5c58a0e578`.
One shared wallet runtime serves Cosmos and an explicit downstream EVM V2 adapter boundary.
V1 privacy writers/prover/codecs and event/log scanning fallback are no longer shipped.

Old V1-specific tests have been retired with those implementations. Their frozen vectors are preserved under
`src/test/resources/conformance/history/v1`, not counted as current compatibility evidence.
Reservation fixture versions are independent of transaction/note versions.

## Active Verification

The SDK JVM suite passed **182 tests per variant** (Debug and Release); the sample passed **2 unit tests per
variant**. The live Cosmos suite has three separately reported tests. Earlier Android API 36 arm64 results are
historical, not evidence of a physical-device run for this change. Library/app ktlint and Android lint, independent
SDK boundary compilation, four native ABI checks, native Go race tests, release AAR/source JAR and the
R8-minified sample build are separate gates. A read-only host run with the generated device profile also confirmed
its three local signing accounts, chain pins, signer/prover-free wallet query and live Prover readiness. It does not exercise Android SQLite, Keystore or UI.
Lint passing does not mean there are no advisory warnings.

- Tagged Go uint128 bytes, canonical decimals, upper-field-bit rejection and overflow-aware planning.
- Full uint128 note/storage rows, unbounded aggregate wallet accounting and fail-closed unspent refresh.
- Four Suite 2 audit KATs, Go note/disclosure/Aux vectors, every Disclosure policy and both digest families.
- Genesis/circuit/key/PoP pins, full uint64 epochs, same-height reads and conservative runtime validation.
- Typed scan partial-event resume, atomic checkpoint/CAS, corruption rejection, rollback and spent reconciliation.
- Atomic multi-input reservation, lease owner/token checks, failed proof cleanup and ambiguous-broadcast recovery.
- Immutable intent/PI23, actual normal-note witness layouts, exact V2 HTTP and response binding.
- All four Cosmos message/sign-document/signed-frame bytes against tagged Go protobuf/Cosmos types.
- EVM chain/signer/value/deployment/simulation/acknowledgement/receipt guards through a test V2 ABI adapter.
- One-shot app API, final-withdraw-only relay, user-paid helper preparation and private approval details.
- Reader-only all-asset restore, one-height incremental balances, partial/unknown versus zero, persisted-row demotion, and conflicting spent evidence.
- The reader and spender observe the same input reservation. Closing an approval screen or failing to journal preparation releases unsubmitted inputs; attempted sends are not retried.
- Cancellation while dispatching a ready handle back to the caller discards its otherwise lost reservation.
- No implicit legacy routes, codecs or default proof-verification bypass in the wallet path.
- Root creation height is independent of query block height; idle blocks no longer break path preparation.
- Missing/conflicting snapshot headers, surplus nullifier results, invalid Cosmos receipts and malformed EVM RPC
  quantities do not become successful reads or submissions. Cancellation does not trigger another broadcast.
- Randomized pair selection is compared against exhaustive small-wallet results. Tests cover 12,000 notes,
  an exact batch where greedy selection fails, insufficient balance before fees, and uint128 reservation hashing.
- Incomplete spend evidence quarantines the entire affected operation without modifying unrelated reservations;
  one worker cannot silently replace another worker's lease or append inputs to a live operation.

## Local Cosmos V2 E2E

The [reproducible harness](COSMOS_V2_LOCAL_E2E.md) builds actual node/prover binaries from the pinned tag
and uses one matching development artifact bundle. All three tests passed against real HTTP services:

- Complete wallet flow: 12 committed transactions covering deposit, zero notes, transfer, batch/change,
  exact-note preparation, direct withdrawal, final-only relay withdrawal, merge and transfer after merge.
- Full batch capacity: 3 committed transactions including a 16-input/32-output batch; the observed
  full batch used 21,602,594 gas in the reviewed run. This is a local correctness sample, not a fee policy or performance guarantee.
- Recovery: 2 committed transactions with approval expiry, reservation exclusion and injected acknowledgement
  loss after actual execution. Scan reconciles Unknown to ConfirmedSpent without write retry.

All 17 transactions committed successfully. Tests compare transparent debits/credits, user versus relayer fees,
scan-derived balances, spent nullifiers/reservations and module reserve invariants. They also decrypt on-chain
public/recipient/self-view Disclosure, resume single-output pages and reconstruct rows/checkpoints.
Both query and root metadata heights are exercised across blocks with no commitment changes.
Live XML/HTML reports use separate `cosmosV2LiveE2e` directories and are not overwritten by ordinary unit tests.

## Real Proof Evidence

`privacy_groth16_v2_go_v0_6_1.json` contains actual Deposit, Withdraw, Transfer and Batch proofs generated
and verified with exact upstream circuits and a fresh development setup. Witnesses originate from normal Android
synthetic notes, including amounts of 2^64 and depth-32 paths. Batch uses the 16/32-capacity circuit with two active
inputs/outputs, not a full-activity benchmark.

The default native verifier, default proof session and new wallet preparation assembly accept those real proofs.
Changing each of the 23 public fields, VKs, valid on-curve proof points, framing/counts and fake infinity proofs fails.
Offline public transfer, final-withdraw and exact-note helper tests use the same real verifier with chain test doubles.
Some focused unit tests intentionally interrupt the prover after witness construction. The separate live suite now
proves and broadcasts zero-note helpers, batch/change, full 16/32 batch and both withdrawals against actual services.
Codec/lifecycle synthetic proof fixtures are not proving-success evidence.

Android API 36 arm64 instrumentation exercises real JNI verification. Four ABIs are cross-compiled and checked
for JNI exports and 16 KB ELF alignment; the emulator runtime uses 4 KB pages.
Go race/fuzz/adversarial decoding checks are documented in [native verification](NATIVE_PROOF_VERIFICATION.md).

## Reproduce

```sh
./gradlew :clairveil:ktlintCheck :app:ktlintCheck
./gradlew :clairveil:testDebugUnitTest :clairveil:testReleaseUnitTest :app:testDebugUnitTest
./gradlew :app:testReleaseUnitTest :app:assembleRelease :app:assembleDebugAndroidTest :app:lintDebug
./gradlew :clairveil:verifySdkBoundaries :clairveil:verifyAuditVerifierBinaries
./gradlew :clairveil:lintDebug :clairveil:assembleRelease :clairveil:releaseSourcesJar :app:assembleDebug
./gradlew :clairveil:connectedDebugAndroidTest
bash tools/cosmos-v2-e2e.sh serve # separate terminal
bash tools/cosmos-v2-e2e.sh test
bash tools/sample-app-local.sh check # read-only, no device or broadcast
bash tools/cosmos-v2-e2e.sh stop
```

Source builds/tests need the documented Go/NDK/JDK toolchain; AAR consumers do not.
Architecture gates independently compile shared, Cosmos and EVM sources and enforce package/file/dependency rules.
Release inspection must exclude test/historical fixtures, witness material, proving keys and removed V1 classes.

## Not Established

No production trusted-setup approval, independent cryptographic audit, constant-time JVM arithmetic,
native secret-memory kernel, EVM live E2E, physical-device E2E, 16 KB-runtime execution
or minified-device execution is claimed. A deployment-specific EVM V2 ABI and authenticated relay service
remain integration responsibilities. Local verification cannot reverse witness disclosure to a trusted prover.
The live relay test uses a separate local signer, not a network relay server. In-memory note/reservation stores
and reconstructed rows/checkpoints do not establish Room/SQLCipher or actual process-death durability.

The pinned native dependency combination previously passed a reachable-function vulnerability check, but
module/package advisories remain. This is not a declaration that every dependency is vulnerability-free.
