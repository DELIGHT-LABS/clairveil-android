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
- `MsgDeposit`, `MsgTransfer`, `MsgWithdraw`.
- REST/gRPC-gateway queries under `/clairveil/privacy/v1`.
- external prover HTTP paths `/v1/prover/transfer` and `/v1/prover/withdraw`.
- conformance fixtures under `x/privacy/client/sdk/conformance/testdata`.

## Clairveil EVM

```text
io.clairveil.evm
```

This package follows the Clairveil EVM `private/introduce-privacy` precompile surface:

- precompile address.
- function selectors and ABI tuple shapes.
- event topic/log schema.
- amount handling.
- Cosmos REST query strategy for tree/nullifier/Merkle/events.
- prover payload hash compatibility.
- withdraw and relayed-withdraw support policy.

The `clairveiljs` EVM transport remains useful as a compatibility reference, while Android exposes a
neutral Clairveil EVM adapter.

## Cosmos Event Scanning

Current Clairveil event scanning uses REST:

```text
GET /clairveil/privacy/v1/events
```

The Cosmos adapter fetches event pages. Core decrypts normalized event payloads and merges recovered
notes into the app's note store.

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
    suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
}
```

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
- prover request/response versions and payload hashes are validated.
- user disclosure and audit disclosure verify correctly.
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
