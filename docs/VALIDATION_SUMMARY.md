# Validation Summary

This document summarizes the current validated design direction for `clairveil-android`.

## Verdict

The internal split into `core`, `cosmos`, `evm`, `prover`, `storage`, and `conformance` is
correct.

The initial published library should be a single artifact:

```text
io.clairveil:clairveil-android
```

The implementation targets the Clairveil reference Cosmos contract and the Clairveil EVM privacy
precompile ABI in the same Android artifact.

Current upstream compatibility baseline: Clairveil `v0.4.0`.

## Stable Now

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.storage
io.clairveil.conformance
```

These can be implemented against the current Clairveil repo contracts:

- `clairveil.privacy.v1` proto package.
- `MsgDeposit`, `MsgTransfer`, `MsgBatchTransfer`, `MsgWithdraw`.
- REST/gRPC-gateway queries under `/clairveil/privacy/v1`.
- external prover HTTP paths for deposit, transfer, withdraw, and batch transfer, including the
  canonical `/v1/prover/deposit` payload/response binding.
- conformance fixtures under `x/privacy/client/sdk/conformance/testdata`.

## Clairveil EVM

```text
io.clairveil.evm
```

This package follows the current Clairveil-compatible Maroo testnet privacy precompile surface:

- precompile address.
- function selectors and ABI tuple shapes.
- event topic/log schema.
- payable deposit amount handling through EVM transaction value.
- Cosmos REST query strategy for tree/nullifier/Merkle/events.
- prover payload hash compatibility.
- withdraw and relayed-withdraw support policy.

The `clairveiljs` EVM transport remains useful as a compatibility reference, while Android exposes a
neutral Clairveil EVM adapter.

Live Maroo testnet smoke was run against `https://rpc-testnet.maroo.io` in August 2026:

- `eth_chainId` returned `450815`.
- `eth_call` reached the privacy precompile at `0x100000000000000000000000000000000000000b` for
  deposit, transfer, and withdraw using the current Android selectors.
- Android ABI unit coverage now pins the published Maroo testnet selectors, including
  `transferWithAuthorization`, `withdrawWithAuthorization`, `batchTransferWithAuthorization`, and
  `singleProofBatchTransferWithAuthorization`.
- deposit with a canonical SDK encrypted-note envelope advanced to deposit proof verification.
- canonical SDK transfer calldata advanced to historical-root validation.
- withdraw rejected `aokrw`, accepted `atokrw`, and required privacy payload `chainId =
  maroo-testnet-1` before reaching root validation.
- `withdrawWithAuthorization` reached the authorization route; the test address used for smoke has
  EIP-7702 delegation code, so the precompile rejected it with the no-EVM-code authorization guard.
- Recent `eth_getLogs` scans over the precompile address found no privacy events in the last
  50,000 blocks, so full scan/recovery E2E still needs a funded signer and successful state-changing
  transaction.

## Cosmos Event Scanning

Current Clairveil note sync should prefer typed REST:

```text
POST /clairveil/privacy/v1/privacy_scan
```

The Cosmos adapter fetches typed pages and validates each response before advancing the stored
cursor. Validation checks requested cursor/limits, strict output ordering, summary/output identity,
fixed payload version, encrypted envelope kind, batch disclosure framing, zero-output withdraw
summary handling, BN254 canonical field elements, public disclosure plaintext/digest binding,
terminal output completeness, cross-page batch self-view validation state, and `has_more` cursor
progress. If typed scan exists but returns malformed data, the SDK must fail closed rather than
silently falling back to legacy event queries.

Legacy scan/event queries remain compatibility fallback surfaces only when typed scan is unavailable.
Core decrypts normalized event payloads and merges recovered notes into the app's note store.
The note store must persist both `PrivacyScanCursorV1` and `PrivacyScanValidationStateSnapshotV2`
through `commitScan` so interrupted batch pages remain fail-closed after restart.

Deposit events need:

```text
encrypted_note
commitment
height
tx hash
```

Shielded transfer events need:

```text
cipher_text_1
cipher_text_2
new commitments
nullifiers
disclosure fields
height
tx hash
```

## Withdraw Rule

`MsgWithdraw` is exact-match only and has no output note fields.

Clients must not create dummy values for:

```text
new_note_commitment
encrypted_note
```

If there is no exact-match note, the wallet should guide the user to create the desired note size
through a shielded self-transfer first.

## Prover Rule

The Android library should not assume an embedded prover.

Use an adapter:

```kotlin
interface ClairveilProverClient {
    suspend fun health(): ClairveilProverRuntimeStatus
    suspend fun readiness(): ClairveilProverRuntimeStatus
    suspend fun proveDeposit(request: DepositProverRequest): DepositProof
    suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
    suspend fun proveBatchTransfer(request: BatchTransferProverRequest): PreparedBatchTransferProof
}
```

The v0.4 deposit path validates the complete public contract: NoteV1 commitment recomputation,
strict request/response versions and JSON shape, canonical lowercase hex, canonical compressed
BN254 public keys, and a canonical 164-byte Groth16 frame. HTTP error status/code/retryability and
the health/readiness route inventory are preserved as typed models.

Remote prover payloads are privacy-sensitive. Do not log request bodies, response bodies, bearer
tokens, Merkle paths, note randomness, nullifiers, or disclosure plaintext.

## NoteStore Rule

The SDK should define a note-store interface and helper models, not force Room.

Allowed in core:

```text
ClairveilNoteStore interface
StoredNote model
note serialization
scan merge helper
spent-state helper
rollback/rescan helper
```

App-owned policy:

```text
Room or SQLCipher implementation
Android Keystore policy
backup/export policy
view key retention
crash/analytics redaction
account reset and rescan UX
```

An optional Room sample is useful, but it should not be a mandatory dependency.

## Required Release Gate

Every release must pass conformance fixtures:

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

Minimum checks:

- root seed, spend key, view key, disclosure key, and shielded address match fixtures.
- note commitment and nullifier calculations match fixtures.
- transfer and withdraw payload hashes match fixtures.
- batch-transfer payload/prover contracts match fixtures.
- EVM single-proof batch planning, current-root path refresh, reservation-to-submission lifecycle,
  direct batch ABI round trips, per-item scan recovery, and receipt binding are covered.
- prover request/response versions and payload hashes are validated.
- user disclosure and audit disclosure verify correctly.
- `privacy_scan` v2 and nullifier status refresh fail closed on malformed or unavailable evidence.
- minified Android release build still passes serialization and fixture tests.

## Final Design Shape

```text
io.clairveil:clairveil-android

io.clairveil.core
  privacy primitives
  note/decryption/planning/disclosure
  errors/schema validation

io.clairveil.storage
  note-store interfaces/helpers
  serialization/merge/rollback helpers

io.clairveil.prover
  external prover HTTP adapter
  timeout/auth/response validation

io.clairveil.cosmos
  REST/gRPC-gateway queries
  generated proto tx models
  Cosmos signing/broadcast adapters

io.clairveil.evm
  EVM RPC and signer interfaces
  Clairveil EVM privacy ABI adapter
  ClairveilEvmClient high-level chain gateway

io.clairveil.conformance
  fixture loading
  reusable compatibility tests
```

Future extraction can split these packages into separate Maven artifacts, but the first release
should keep one install coordinate for easier consumer onboarding.
