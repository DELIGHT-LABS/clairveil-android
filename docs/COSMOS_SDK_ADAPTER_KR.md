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
  privacy_scan
  commitment
  nullifier
  nullifiers
  merkle_path
  commitment_paths_at_root
  reserve
  asset registry
  transparent bank balance
  account_number / sequence

Submit:
  MsgDeposit
  MsgTransfer
  MsgBatchTransfer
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
/clairveil/privacy/v1/privacy_scan
/clairveil/privacy/v1/commitment/{commitment}
/clairveil/privacy/v1/nullifier/{nullifier}
/clairveil/privacy/v1/nullifiers
/clairveil/privacy/v1/merkle_path/{commitment}
/clairveil/privacy/v1/commitment_paths_at_root
/clairveil/privacy/v1/reserve/{denom}
/clairveil/privacy/v1/assets/by_denom/{denom}
/clairveil/privacy/v1/assets/by_id/{asset_id}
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
    suspend fun getAssetByDenom(canonicalDenom: String): AssetRegistryLookup
    suspend fun getAssetById(assetId: Bytes32): AssetRegistryLookup
    suspend fun getCommitmentPathsAtRoot(
        commitments: List<Bytes32>,
        root: Bytes32,
        snapshotHeight: Long
    ): CommitmentPathsAtRoot
    suspend fun getPrivacyScan(cursor: PrivacyScanCursorV1): PrivacyScanPageV2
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

MsgBatchTransfer:
  1..16 input notes
  1..32 output notes
  one BatchJoinSplit16x32 proof
  payload digest and effect roots must match the fixed batch-transfer contract
  input Merkle paths must be refreshed against one `CommitmentPathsAtRoot` snapshot
  batch proving uses POST /v1/proofs/batch-transfer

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
  expiration은 local wall-clock time이 아니라 latest chain block time(`chainNowUnix`) 기준으로 검사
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

현재 Clairveil note scan은 typed privacy scan endpoint를 우선 사용하고, 해당 endpoint가 없을 때만
legacy event feed로 fallback합니다.

```text
POST /clairveil/privacy/v1/privacy_scan
GET  /clairveil/privacy/v1/scan_events
GET  /clairveil/privacy/v1/events
```

Scan logic:

```text
1. height, global_sequence, output_index를 포함한 `privacy_scan` v2 cursor로 page를 조회.
2. event summary와 output을 output_count가 채워질 때까지 누적.
3. complete deposit, transfer, batch-transfer output만 복호화.
4. 복호화에 성공한 note만 저장.
5. batch `checkNullifiers`로 nullifier status를 refresh하며, unknown은 spendable이 아님.
6. scan evidence의 spent nullifier를 반영.
7. note, nullifier status, spent marker, cursor를 `commitScan`으로 함께 저장.
8. 갱신된 note store 기준으로 spent reservation을 reconcile.
```

Event fetching은 `io.clairveil.cosmos` 책임입니다. Note decryption과 merge helper는
`io.clairveil.core`, `io.clairveil.storage` 책임입니다.

Production note-store 구현은 `PrivacyScanCursorV1`을 그대로 저장해야 합니다. typed cursor를 legacy
height/sequence cursor로 변환하면 `output_index`가 사라져 event 하나가 page boundary에서 쪼개질 때
output을 중복 처리하거나 건너뛸 수 있습니다.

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
