# Cosmos SDK Adapter (KR)

## 목적

`io.clairveil.cosmos`는 Clairveil module을 Cosmos SDK API로 노출하는 chain을 위한 package입니다.

현재 로컬 Clairveil prototype과 향후 Cosmos-facing deployment를 지원해야 합니다. 이 package는
`io.clairveil:clairveil-android` 안에서 첫 번째 stable chain adapter입니다.

## 책임

```text
Query:
  tree_state
  audit_config
  disclosure_config
  circuit_config
  events
  scan_events
  commitment
  nullifier
  nullifiers
  merkle_path
  reserve
  transparent bank balance
  account_number / sequence

Submit:
  MsgDeposit
  MsgTransfer
  MsgWithdraw
  TxBody
  AuthInfo
  SignDoc
  TxRaw
  broadcast
  tx lookup
```

Privacy module query는 REST/gRPC-gateway로 노출되는 gRPC service입니다. Android client는 일반 HTTP로
LCD/API endpoint를 호출합니다.

```text
GET <rest-url>/clairveil/privacy/v1/events
```

## 필요한 REST Surface

Adapter는 아래 endpoint를 기대합니다.

```text
/clairveil/privacy/v1/tree_state
/clairveil/privacy/v1/audit_config
/clairveil/privacy/v1/disclosure_config
/clairveil/privacy/v1/circuit_config
/clairveil/privacy/v1/events
/clairveil/privacy/v1/scan_events
/clairveil/privacy/v1/commitment/{commitment}
/clairveil/privacy/v1/nullifier/{nullifier}
/clairveil/privacy/v1/nullifiers
/clairveil/privacy/v1/merkle_path/{commitment}
/clairveil/privacy/v1/reserve/{denom}
/cosmos/bank/v1beta1/balances/{address}
/cosmos/base/tendermint/v1beta1/node_info
/cosmos/auth/v1beta1/account_info/{address}
/cosmos/tx/v1beta1/txs
```

Dev chain이 `/cosmos/auth/v1beta1/accounts/{address}`만 노출한다면 fallback으로 지원할 수는 있지만,
preferred contract로 보지는 않습니다.

아래 interface 뒤에 구현합니다.

```kotlin
interface ClairveilCosmosApi {
    suspend fun getChainReport(): CosmosChainReport
    suspend fun getEvents(cursor: CosmosScanCursor): CosmosEventPage
    suspend fun getScanEvents(cursor: CosmosScanCursor): ScanEventsPage
    suspend fun getCommitmentInfo(commitment: Bytes32): CommitmentInfo
    suspend fun isNullifierUsed(nullifier: Bytes32): Boolean
    suspend fun checkNullifiers(nullifiers: List<Bytes32>): List<NullifierStatus>
    suspend fun getMerklePath(commitment: Bytes32): MerklePath
    suspend fun getAuditConfig(): AuditConfig
    suspend fun getDisclosureConfig(): DisclosureConfig
    suspend fun getCircuitConfig(): CircuitConfig
    suspend fun getReserve(denom: String): ReserveState
    suspend fun getAccountInfo(address: String): CosmosAccountInfo
    suspend fun broadcastTx(txRaw: ByteArray): CosmosTxResult
}
```

## Transaction Builder

Cosmos-specific transaction building은 `io.clairveil.cosmos` 안에 있어야 합니다. Production binding은
아래 proto에서 generate하는 것이 맞습니다.

```text
proto/clairveil/privacy/v1/tx.proto
proto/clairveil/privacy/v1/query.proto
proto/clairveil/privacy/v1/genesis.proto
```

Generated proto binding을 사용할 수 있게 되면 message field number를 손으로 유지하지 않습니다.

```kotlin
class CosmosClairveilTxBuilder {
    fun buildDepositMsg(...)
    fun buildTransferMsg(...)
    fun buildWithdrawMsg(...)
    fun buildSignDoc(...)
    fun buildTxRaw(...)
}
```

이 코드는 `io.clairveil.core`로 새면 안 됩니다.

중요한 message constraint:

```text
MsgDeposit:
  creator
  amount string, e.g. 100uclair
  note_commitment
  encrypted_note
  proof

Cosmos deposit은 `DepositCircuit` proof bytes가 필요합니다. Android SDK는 proof가 준비된
`DepositSubmitRequest`를 `submitDeposit`으로 받으며, local/WASM/CLI deposit proving은 deposit prover
contract가 확정되기 전까지 앱 또는 adapter 책임으로 남겨둡니다.

MsgTransfer:
  2 input notes
  2 output notes
  user disclosure fields
  mandatory audit disclosure fields
  optional sender self-view disclosure fields
  2 view tags aligned with outputs

MsgWithdraw:
  exact-match note only
  no output note fields
  no dummy new_note_commitment
  no dummy encrypted_note

Prepared/relayed withdraw:
  user client builds PreparedWithdrawPayload
  relayer uses the same MsgWithdraw type URL
  relayer address becomes creator
  payload recipient stays the transparent withdraw recipient
  payload_hash, chain_id, denom, recipient prefix, and expiration must validate before submit
```

## Address Model

Cosmos mode는 아래 값을 사용할 수 있습니다.

```text
transparent address: clair1...
shielded address: clairs1...
amount: 1uclair
```

이 값들은 Cosmos adapter concern입니다. Core는 가능한 한 normalized value를 받아야 합니다.

Reference constant:

```text
transparent prefix: clair
shielded prefix: clairs
reference denom: uclair
default local chain-id: clairveil-local-1
```

Downstream chain은 config를 통해 chain-id, denom, endpoint, fee, gas policy를 바꿀 수 있습니다.

## Signer

Adapter는 아래 두 방식을 모두 지원해야 합니다.

- SDK가 제공된 key로 내부 sign.
- Host wallet이 외부에서 sign하고 signed bytes를 반환.

권장 interface:

```kotlin
interface CosmosClairveilSigner {
    suspend fun signDirect(signDocBytes: ByteArray): ByteArray
    suspend fun publicKey(): ByteArray
    suspend fun address(prefix: String): String
}
```

Signer address는 Cosmos tx sign doc에서 사용하는 public key와 일치해야 합니다. 일치하지 않으면
broadcast가 signer/pubkey mismatch error로 실패합니다.

## Event Scanning

현재 Clairveil note scan은 privacy event feed를 REST로 읽습니다.

```text
GET /clairveil/privacy/v1/events
```

Scan logic:

```text
1. Fetch privacy events with pagination.
2. For deposit events, read encrypted_note.
3. For shielded_transfer events, read cipher_text_1 and cipher_text_2.
4. Try to decrypt with the wallet root seed/viewing material.
5. Store only successfully decrypted notes.
6. Query nullifier status to mark spent notes.
7. Persist height/tx hash/cursor for rescan and rollback.
```

Event fetching은 `io.clairveil.cosmos` 책임입니다. Note decryption과 merge helper는
`io.clairveil.core`, `io.clairveil.storage` 책임입니다.

## Local Development

Local test는 endpoint 값을 environment에서 받아야 합니다.

```text
LCD/API: <rest-url>
Prover:  <prover-url>
```

Android 실기기에서 local node를 테스트할 때는 `adb reverse` 또는 LAN에서 접근 가능한 host address 같은
device-specific routing이 필요할 수 있습니다. 이런 값은 SDK behavior가 아니라 local test documentation에
둡니다.

```text
adb reverse tcp:<device-port> tcp:<host-port>
```

이 값은 local test configuration이어야 하며 core library behavior가 아니어야 합니다.
