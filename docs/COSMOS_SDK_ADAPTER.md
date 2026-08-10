# Cosmos SDK Adapter

## Purpose

`io.clairveil.cosmos` exists for chains exposing the Clairveil module through Cosmos SDK APIs.

It should support the current local Clairveil prototype and any future Cosmos-facing deployments.
This is the first stable chain adapter package inside `io.clairveil:clairveil-android`.

Compatibility baseline: Clairveil `v0.4.0`.

## Responsibilities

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

The privacy module queries are gRPC services exposed through REST/gRPC-gateway. Android clients
call the LCD/API endpoint over normal HTTP, for example:

```text
GET <rest-url>/clairveil/privacy/v1/events
```

## Required REST Surface

The adapter expects these endpoints:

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

If a dev chain exposes only `/cosmos/auth/v1beta1/accounts/{address}`, support it as a fallback
adapter detail, not as the preferred contract.

These should be implemented behind:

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

Cosmos-specific transaction building should stay in `io.clairveil.cosmos`, and production bindings
should be generated from:

```text
proto/clairveil/privacy/v1/tx.proto
proto/clairveil/privacy/v1/query.proto
proto/clairveil/privacy/v1/genesis.proto
```

Do not hand-maintain message field numbers once generated proto bindings are available.

```kotlin
class CosmosClairveilTxBuilder {
    fun buildDepositMsg(...)
    fun buildTransferMsg(...)
    fun buildWithdrawMsg(...)
    fun buildSignDoc(...)
    fun buildTxRaw(...)
}
```

This code must not leak into `io.clairveil.core`.

Important message constraints:

```text
MsgDeposit:
  creator
  amount string, e.g. 100uclair
  note_commitment
  encrypted_note
  proof

Cosmos deposit requires `DepositCircuit` proof bytes. `ClairveilCosmosClient.deposit` requests the
canonical v0.4 proof through `ClairveilProverClient`; lower-level callers may still submit a
proof-ready `DepositSubmitRequest` through `submitDeposit`.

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
  expiration must be checked against latest chain block time (`chainNowUnix`), not local wall-clock time
```

## Clairveil v0.4.0 Notes

Clairveil `v0.4.0` keeps the public protobuf transaction/query wire contract compatible with
`v0.3.1`, but it adds the canonical language-neutral `POST /v1/prover/deposit` HTTP contract.
Android deposit flows must send the versioned `payload` object, validate the response envelope,
verify `proof.note_commitment_hex` equals the submitted commitment, and require the 164-byte proof
before building `MsgDeposit` or EVM deposit calldata.

Typed note sync should prefer `POST /clairveil/privacy/v1/privacy_scan`. The SDK validates each page
against the requested `(height, global_sequence, output_index)` cursor, requested limits, summary and
output ordering, event/output identity, fixed payload versions, encrypted envelope kinds, and
batch-transfer disclosure framing before it advances the stored cursor. Validation also rejects
non-canonical BN254 field elements, mismatched public disclosure plaintext/digests, incomplete
terminal output prefixes, and mixed batch self-view disclosure state across cursor pages. If typed
scan is available but malformed, the client must fail closed instead of silently falling back to
legacy events.

`DepositWithFunder` is a trusted in-process keeper API for downstream EVM precompile or policy
adapters. It is not a public protobuf `Msg`, gRPC method, REST method, or Android client transaction.
The Android SDK should therefore keep normal public `MsgDeposit` encoding unchanged. Chain adapters
that expose EVM deposit funding must enforce authenticated caller-to-Cosmos creator mapping,
fixed escrow/funder policy, exact `msg.value` to native-denom amount matching, and outer rollback in
the chain runtime rather than in the Android SDK.

## Address Model

Cosmos mode may use:

```text
transparent address: clair1...
shielded address: clairs1...
amount: 1uclair
```

These are Cosmos adapter concerns. Core should receive normalized values where possible.

The reference constants are:

```text
transparent prefix: clair
shielded prefix: clairs
reference denom: uclair
default local chain-id: clairveil-local-1
```

Downstream chains may change chain-id, denom, endpoints, fees, and gas policy through config.

## Signer

The adapter should support both:

- SDK signs internally from a provided key.
- Host wallet signs externally and returns signed bytes.

Suggested interface:

```kotlin
interface CosmosClairveilSigner {
    suspend fun signDirect(signDocBytes: ByteArray): ByteArray
    suspend fun publicKey(): ByteArray
    suspend fun address(prefix: String): String
}
```

The signer address must match the public key used in the Cosmos tx sign doc. If it does not,
broadcast fails with signer/pubkey mismatch errors.

## Event Scanning

Current Clairveil note scan prefers the typed privacy scan endpoint and falls back to older event
feeds only when that endpoint is unavailable:

```text
POST /clairveil/privacy/v1/privacy_scan
GET  /clairveil/privacy/v1/scan_events
GET  /clairveil/privacy/v1/events
```

Scan logic:

```text
1. Fetch `privacy_scan` v2 pages with full cursor fields: height, global_sequence, output_index.
2. Accumulate event summaries and outputs until each event's output_count is complete.
3. Decrypt only complete deposit, transfer, and batch-transfer outputs.
4. Store only successfully decrypted notes.
5. Refresh nullifier status with batch `checkNullifiers`; unknown is not spendable.
6. Apply spent nullifiers from scan evidence.
7. Commit notes, nullifier statuses, spent markers, cursor, and privacy-scan validation state
   together through `commitScan`.
8. Reconcile spent reservations from the updated note store.
```

Event fetching belongs to `io.clairveil.cosmos`. Note decryption and merge helpers belong to
`io.clairveil.core` and `io.clairveil.storage`.

Production note-store implementations should persist `PrivacyScanCursorV1` exactly. Converting the
typed cursor to a legacy height/sequence cursor loses `output_index` and can replay or skip outputs
when a page boundary splits one event.

Production note-store implementations must also persist `PrivacyScanValidationStateSnapshotV2`
with the cursor. The state is normally empty, but it is required when a batch-transfer event is split
across pages so the SDK can enforce the all-or-none self-view disclosure rule after process restart.

## Local Development

Local tests should receive endpoint values from their environment:

```text
LCD/API: <rest-url>
Prover:  <prover-url>
```

For Android devices, local-node testing may require device-specific routing such as `adb reverse`
or a LAN-reachable host address. Keep those values in local test documentation, not in SDK behavior.

```text
adb reverse tcp:<device-port> tcp:<host-port>
```

This should be local test configuration, not core library behavior.
