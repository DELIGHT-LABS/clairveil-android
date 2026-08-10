# Implementation Porting Notes (KR)

## Source Files

현재 prototype file:

```text
ClairveilContract.kt
ClairveilScreen.kt
ClairveilWalletService.kt
ClairveilViewModel.kt
ClairveilModule.kt
ClairveilTxBroadcaster.kt
ClairveilCrypto.kt
ClairveilPrivacyClient.kt
```

## File Mapping

```text
ClairveilCrypto.kt
  -> mostly io.clairveil.core

ClairveilPrivacyClient.kt
  -> split internally into io.clairveil.cosmos, io.clairveil.evm, io.clairveil.prover, io.clairveil.storage

ClairveilTxBroadcaster.kt
  -> io.clairveil.cosmos only
  -> not used by EVM precompile mode

ClairveilWalletService.kt
  -> high-level service
  -> remove Cosmos-only wallet source assumptions

ClairveilContract/ViewModel/Screen
  -> host app or optional UI layer
```

## Current App Boundary

Host app은 wallet-specific dependency만 유지해야 합니다.

```text
selected wallet/keyset lookup
mnemonic or private-key derivation
TrustWallet EVM transaction signing
screen state and user-facing reports
```

재사용 가능한 privacy behavior는 `io.clairveil.evm`에 속합니다.

```text
ClairveilEvmAccount derivation from EVM root signature
ClairveilEvmSession state
ClairveilEvmRecoveredNote scan results
note merge and spent-nullifier application
display/base-unit parsing and formatting
EVM address to configured bech32 conversion
deposit, scan, transfer, withdraw orchestration
relayed withdraw preparation/submission helpers
user disclosure encode/decode helpers
```

권장 porting 순서:

```text
1. Create the single library artifact io.clairveil:clairveil-android.
2. Extract core math and payload logic.
3. Add conformance fixture tests.
4. Extract external prover client.
5. Extract Cosmos REST/query/tx adapter.
6. Keep local verification working against Clairveil.
7. Add the Clairveil EVM client surface.
8. Route Clairveil EVM privacy state changes through the EVM precompile ABI.
```

## EVM Precompile에서 완전히 제거할 것

이 section은 구현된 Clairveil EVM precompile adapter에만 적용됩니다. 아래 요소들은 현재 Clairveil reference
chain에 필요하므로 `io.clairveil.cosmos`에서는 제거하지 않습니다.

`ClairveilTxBroadcaster.kt`에서:

```text
Cosmos TxBody
Cosmos AuthInfo
Cosmos SignDoc
Cosmos TxRaw
Cosmos SIGN_MODE_DIRECT
account_number
sequence
MsgDeposit protobuf encoding
MsgTransfer protobuf encoding
MsgWithdraw protobuf encoding
/cosmos/tx/v1beta1/txs broadcast
```

`ClairveilCrypto.kt`에서:

```text
ClairveilPreparedMessage.Deposit
ClairveilPreparedMessage.Transfer
ClairveilPreparedMessage.Withdraw
typeUrl = /clairveil.privacy.v1.MsgDeposit
typeUrl = /clairveil.privacy.v1.MsgTransfer
typeUrl = /clairveil.privacy.v1.MsgWithdraw
```

대체:

```text
EvmCall produced by ClairveilPrivacyAbiAdapter
ClairveilEvmPrivacyCall decoded from historical transaction input
ABI calldata
```

EVM replacement는 `ClairveilPrivacyAbiAdapter` 뒤에 유지합니다. 이렇게 하면 SDK가 configured tuple ABI와
future chain ABI revision을 분리할 수 있습니다.

## Core에 유지할 것

유지하고 정리할 항목:

```text
derivePrivacyMaterial
scanEvents
markSpent
buildDepositMaterial, minus Cosmos message field
buildTransferPayload
buildTransferProverRequest
parseTransferProof
buildWithdrawProverPayload, with EVM recipient support
buildWithdrawProverRequest
parseWithdrawProof
planTransfer
planWithdraw
decodeUserDisclosure
MiMC
AES-GCM
Edwards point code
note commitment
nullifier
disclosure digest
payload hash
stable error codes
schema validation
note serialization
scan merge/rollback helpers
```

Core는 HTTP call, EVM RPC, Cosmos signing, Room, UI state를 소유하면 안 됩니다.

## EVM에서 바뀌는 것

```text
root signing:
  Cosmos address/pubkey message
  -> EVM personal_sign or EIP-712 message

recipient:
  clair1...
  -> 0x... address for withdraw

amount:
  "1uclair"
  -> BaseUnits plus configured denom, encoded as a canonical coin string in the current tuple ABI

event scan:
  LCD events page/height
  -> eth_getLogs block/log cursor

broadcast:
  Cosmos TxRaw
  -> EVM signed transaction
```

이 차이는 explicit EVM abstraction에 격리합니다. 그래야 future chain ABI, event schema, signing fixture 변경이
`io.clairveil.core`로 새지 않습니다.

## Cosmos에 유지할 것

Stable Cosmos adapter는 아래를 유지해야 합니다.

```text
REST/gRPC-gateway privacy queries
POST /clairveil/privacy/v1/privacy_scan
POST /clairveil/privacy/v1/nullifiers
POST /clairveil/privacy/v1/commitment_paths_at_root
GET /clairveil/privacy/v1/tree_state
GET /clairveil/privacy/v1/merkle_path/{commitment}
MsgDeposit
MsgTransfer
MsgBatchTransfer
MsgWithdraw
Cosmos SignDoc / TxRaw / broadcast
```

중요:

```text
MsgWithdraw has no output note fields.
Do not port legacy new_note_commitment or encrypted_note withdraw values.
```

## Core Material Boundaries

```kotlin
data class DepositMaterial(
    val note: ClairveilNote,
    val commitment: Bytes32,
    val encryptedNote: ByteArray,
)
```

```kotlin
data class TransferMaterial(
    val payload: TransferPayload,
    val proof: TransferProof,
)
```

```kotlin
data class WithdrawMaterial(
    val payload: WithdrawPayload,
    val proof: WithdrawProof,
)
```

실제 구현은 더 풍부한 model을 노출할 수 있지만 boundary는 동일합니다. Core는 privacy material을 만들고,
chain package는 이를 transport-specific submission으로 변환합니다.

```text
io.clairveil.cosmos -> Cosmos Msg*
io.clairveil.evm -> EVM ABI calldata
```

## Important Caution

현재 local endpoint UX를 production SDK로 port하지 않습니다.

```text
restEndpoint = <rest-url>
proverEndpoint = <prover-url>
accountPrefix = <account-prefix>
denom = <native-denom>
```

이 값들은 app/runtime configuration입니다.

## NoteStore Boundary

Prototype app의 note cache를 유일한 official storage implementation으로 port하지 않습니다.

Reusable SDK는 아래를 제공해야 합니다.

```text
ClairveilNoteStore interface
StoredNote model
note serializer/deserializer
scan result merge helper
spent-state helper
rollback/rescan helper
```

App이 결정할 것:

```text
Room vs SQLCipher vs custom encrypted store
Android Keystore usage
backup/export policy
crash/analytics redaction
view key and note cache retention
```

Optional Room sample은 괜찮지만, library가 Room을 강제하면 안 됩니다.

## Porting 중 반드시 추가할 Test

Port를 신뢰하기 전 Android는 아래 fixture를 replay해야 합니다.

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

Local prototype broadcast가 성공했다고 porting이 끝난 것은 아닙니다. Fixture compatibility가 실제 SDK
correctness gate입니다.
