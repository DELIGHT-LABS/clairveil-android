# Validation Summary (KR)

이 문서는 `clairveil-android`의 현재 validated design direction을 요약합니다.

## Verdict

내부를 `core`, `cosmos`, `evm`, `prover`, `storage`, `conformance`로 나누는 방향은 맞습니다.

초기 published library는 single artifact여야 합니다.

```text
io.clairveil:clairveil-android
```

구현은 같은 Android artifact 안에서 Clairveil reference Cosmos contract와 Clairveil EVM privacy precompile
ABI를 target으로 합니다.

## Stable Now

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.storage
io.clairveil.conformance
```

이 package들은 현재 Clairveil repo contract 기준으로 구현할 수 있습니다.

- `clairveil.privacy.v1` proto package.
- `MsgDeposit`, `MsgTransfer`, `MsgWithdraw`.
- `/clairveil/privacy/v1` 아래 REST/gRPC-gateway query.
- external prover HTTP path `/v1/prover/transfer`, `/v1/prover/withdraw`.
- `x/privacy/client/sdk/conformance/testdata` 아래 conformance fixture.

## Clairveil EVM

```text
io.clairveil.evm
```

이 package는 Clairveil EVM `private/introduce-privacy` precompile surface를 따릅니다.

- precompile address.
- function selector와 ABI tuple shape.
- event topic/log schema.
- amount handling.
- tree/nullifier/Merkle/events용 Cosmos REST query strategy.
- prover payload hash compatibility.
- withdraw와 relayed-withdraw support policy.

`clairveiljs` EVM transport는 compatibility reference로 유용합니다. Android는 neutral Clairveil EVM adapter를
노출합니다.

## Cosmos Event Scanning

현재 Clairveil event scanning은 REST를 사용합니다.

```text
GET /clairveil/privacy/v1/events
```

Cosmos adapter는 event page를 가져옵니다. Core는 normalized event payload를 복호화하고 recovered note를
app note store에 merge합니다.

Deposit event에 필요한 값:

```text
encrypted_note
commitment
height
tx hash
```

Shielded transfer event에 필요한 값:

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

`MsgWithdraw`는 exact-match only이며 output note field가 없습니다.

Client는 아래 dummy value를 만들면 안 됩니다.

```text
new_note_commitment
encrypted_note
```

Exact-match note가 없다면 wallet은 shielded self-transfer를 통해 원하는 note size를 먼저 만들도록 사용자를
안내해야 합니다.

## Prover Rule

Android library는 embedded prover를 가정하면 안 됩니다.

Adapter를 사용합니다.

```kotlin
interface ClairveilProverClient {
    suspend fun proveTransfer(request: TransferProverRequest): TransferProof
    suspend fun proveWithdraw(request: WithdrawProverRequest): WithdrawProof
}
```

Remote prover payload는 privacy-sensitive합니다. Request body, response body, bearer token, Merkle path,
note randomness, nullifier, disclosure plaintext를 log하지 않습니다.

## NoteStore Rule

SDK는 note-store interface와 helper model을 정의해야 하며 Room을 강제하지 않습니다.

Core에서 허용:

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

Optional Room sample은 유용하지만 mandatory dependency가 되면 안 됩니다.

## Required Release Gate

모든 release는 conformance fixture를 통과해야 합니다.

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

최소 확인 항목:

- root seed, spend key, view key, disclosure key, shielded address가 fixture와 일치.
- note commitment와 nullifier 계산이 fixture와 일치.
- transfer/withdraw payload hash가 fixture와 일치.
- prover request/response version과 payload hash가 검증됨.
- user disclosure와 audit disclosure가 올바르게 verify됨.
- minified Android release build에서도 serialization/fixture test 통과.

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

Future extraction은 이 package들을 별도 Maven artifact로 나눌 수 있지만, 첫 release는 consumer onboarding을
쉽게 하기 위해 하나의 install coordinate를 유지해야 합니다.
