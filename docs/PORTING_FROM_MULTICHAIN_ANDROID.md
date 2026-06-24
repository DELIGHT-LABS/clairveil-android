# Porting From multichain-android

## Source Files

Current prototype files:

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
  -> split internally into io.clairveil.cosmos, io.clairveil.evm, io.clairveil.prover

ClairveilTxBroadcaster.kt
  -> io.clairveil.cosmos only
  -> not used by EVM precompile mode

ClairveilWalletService.kt
  -> high-level service
  -> remove Cosmos-only wallet source assumptions

ClairveilContract/ViewModel/Screen
  -> sample app or optional UI layer
```

## Current App Boundary

The Multichain sample app should keep wallet-specific dependencies only:

```text
selected wallet/keyset lookup
mnemonic or private-key derivation
TrustWallet EVM transaction signing
screen state and user-facing reports
```

Reusable privacy behavior belongs in `io.clairveil.evm`:

```text
ClairveilEvmAccount derivation from EVM root signature
ClairveilEvmSession state
ClairveilEvmRecoveredNote scan results
note merge and spent-nullifier application
display/base-unit parsing and formatting
EVM address to configured bech32 conversion
deposit, scan, transfer, withdraw orchestration
```

Recommended porting order:

```text
1. Create the single library artifact io.clairveil:clairveil-android.
2. Extract core math and payload logic.
3. Add conformance fixture tests.
4. Extract external prover client.
5. Extract Cosmos REST/query/tx adapter.
6. Keep current sample app working against local Clairveil.
7. Add the Clairveil EVM client surface.
8. Route Clairveil EVM privacy state changes through the EVM precompile ABI.
```

## Remove Completely For EVM Precompile

This section applies only when implementing the future Clairveil EVM adapter. Do not remove these from
`io.clairveil.cosmos`, because they are required for the current Clairveil reference chain.

From `ClairveilTxBroadcaster.kt`:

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

From `ClairveilCrypto.kt`:

```text
ClairveilPreparedMessage.Deposit
ClairveilPreparedMessage.Transfer
ClairveilPreparedMessage.Withdraw
typeUrl = /clairveil.privacy.v1.MsgDeposit
typeUrl = /clairveil.privacy.v1.MsgTransfer
typeUrl = /clairveil.privacy.v1.MsgWithdraw
```

Replace with:

```text
ClairveilEvmCall.Deposit
ClairveilEvmCall.Transfer
ClairveilEvmCall.Withdraw
ABI calldata
```

Until Clairveil EVM ABI is final, this replacement should stay behind interfaces such as
`ClairveilPrivacyAbiAdapter`, not concrete production code.

## Keep In Core

Keep and clean up:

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

Core should not own HTTP calls, EVM RPC, Cosmos signing, Room, or UI state.

## Change For EVM

```text
root signing:
  Cosmos address/pubkey message
  -> EVM personal_sign or EIP-712 message

recipient:
  clair1...
  -> 0x... address for withdraw

amount:
  "1uclair"
  -> BigInteger base unit

event scan:
  LCD events page/height
  -> eth_getLogs block/log cursor

broadcast:
  Cosmos TxRaw
  -> EVM signed transaction
```

These are not stable yet. Add them only as explicit EVM abstractions until the chain
team confirms ABI, event schema, and signing fixtures.

## Keep For Cosmos

The stable Cosmos adapter should keep:

```text
REST/gRPC-gateway privacy queries
GET /clairveil/privacy/v1/events
GET /clairveil/privacy/v1/tree_state
GET /clairveil/privacy/v1/merkle_path/{commitment}
GET /clairveil/privacy/v1/nullifier/{nullifier}
MsgDeposit
MsgTransfer
MsgWithdraw
Cosmos SignDoc / TxRaw / broadcast
```

Important:

```text
MsgWithdraw has no output note fields.
Do not port legacy new_note_commitment or encrypted_note withdraw values.
```

## Suggested Intermediate Core Types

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

Chain packages then convert these into:

```text
io.clairveil.cosmos -> Cosmos Msg*
io.clairveil.evm -> EVM ABI calldata
```

## Important Caution

Do not port the current local endpoint UX into production SDK:

```text
restEndpoint = http://127.0.0.1:1317
proverEndpoint = http://127.0.0.1:8080
accountPrefix = clair
denom = uclair
```

Those are sample/dev configuration values.

## NoteStore Boundary

Do not port the sample app's note cache as the only official storage implementation.

The reusable SDK should provide:

```text
ClairveilNoteStore interface
StoredNote model
note serializer/deserializer
scan result merge helper
spent-state helper
rollback/rescan helper
```

The app should decide:

```text
Room vs SQLCipher vs custom encrypted store
Android Keystore usage
backup/export policy
crash/analytics redaction
view key and note cache retention
```

An optional Room sample is fine, but the library should not force Room.

## Must-Add Tests During Porting

Before trusting the port, Android should replay:

```text
privacy_wallet_golden_vectors.json
privacy_browser_signer_provider_contract.json
privacy_wallet_readonly_reference_bundle.json
privacy_prover_example_bundle.json
privacy_prover_http_api_contract.json
privacy_send_capable_reference_flow.json
```

Porting is not complete just because the sample app broadcasts locally. Fixture compatibility is
the actual SDK correctness gate.
