# How the wallet finds its notes

[한국어](V2_RUNTIME_AND_SCAN_KR.md) · [Wallet guide](WALLET_API.md) · [Storage and recovery](WALLET_RECOVERY.md)

When a screen calls `refreshBalance(asset)`, the SDK:

1. Checks the configured network and fixes a committed height for this read.
2. Resumes from the saved **cursor** (scan position), decrypts incoming notes and saves progress atomically.
3. Checks **nullifiers** (on-chain spend markers) at the same height. A missing answer means “unknown”, never “unspent”.
4. Subtracts local reservations only when discovery and verification are complete and the account's reservation index is attached. Otherwise `available` is null.

Cosmos and EVM share this pipeline. It needs neither a signer nor a prover, and it does not fall back to earlier event-log scans. The following tables are for implementers of custom query transports and note stores.

## Trusted Runtime

`V2RuntimeTrust` takes independently authenticated chain ID, genesis nonce, initial height and exact
typed circuit identity. Never bootstrap trust pins from the same unauthenticated query response.
The host supplies endpoints. `ClairveilV2RuntimeLoader` checks the observed chain ID first, then:

| Request | Rule |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | Select committed `state_height` |
| `GET /clairveil/privacy/v2/audit/key_schedule` | Same height |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | Same height, active epoch |
| `circuit_config` / `disclosure_config` | Cross-check pins, V2 contract and node readiness |

If the node exposes block identities, the HTTP adapter reads the audit configuration, key schedule, active key, circuit config and disclosure config at one committed height. It checks that block again before caching the result. When the block endpoint is unavailable and no anchor has been established, the legacy path uses the latest circuit/disclosure cross-checks and reads the audit schedule/key at the audit configuration’s height. It does not cache that result. Once a block has been pinned, a missing block identity is `QUERY_UNAVAILABLE`, and a conflicting hash at the same height is `INVALID_CURSOR`; neither case falls back to latest.

Snapshot requests use `x-cosmos-block-height`. The default HTTP transport requires the response to echo the requested
height in that header or `grpc-metadata-x-cosmos-block-height`. If both or repeated values are present, all must agree.
Configure gateways to forward the headers; a response from “latest” is not an acceptable fallback. Configuration/schedule/key heights must agree.
Custom transports must implement height-bound requests; defaults throw rather than reading latest.
Scan and nullifier responses have no `state_height`; honoring the header remains part of the trusted
provider contract, not a fact independently proven by the body.

Validation covers canonical consensus identity bytes, the exact 261-byte key record, deterministic
key ID, prime-subgroup keys, store prefix/epoch, activation/origin and Schnorr proof of possession.
Epoch uses full uint64 through `BigInteger`; heights and scan sequences support nonnegative signed
`Long` only and reject overflow. PoP proves possession, not governance authorization or inclusion.
No light-client/storage-proof verification is implemented. A trusted query provider is still required.

Read `schedule.halted` and node `manifestAvailable` diagnostics separately.
The manifest flag is not V2 proving readiness and must not disable independently validated local VKs.
Halt blocks new spends but not read-only recovery. Historical scan keys need not equal today's active epoch.

For `CommitmentPathsAtRoot`, `snapshotHeight` is the root creation height, not the query block height.
The wallet resolves it with zero and separately pins `stateHeight` using `x-cosmos-block-height`.
Root, leaf count and returned metadata height bounds are checked; an idle block must not invalidate an unchanged root.
Custom adapters implementing this query must accept the separate nullable `stateHeight` argument.

## Integration

```kotlin
val wallet = client.wallet(network, material, storage, proving)
var progress = wallet.synchronize(maxPages = 20)
while (progress.hasMore) progress = wallet.synchronize(maxPages = 20)
val inventory = wallet.inventory(asset)
```

The host controls scheduling, cancellation, encrypted stores and UI. The wallet assembles the shared reader and
reservation reconciliation. Advanced read-only consumers can use `ClairveilV2Reader` directly.
`JvmClairveilCryptography.forDevelopmentOnly()` is explicit development code, not a constant-time production backend.
Do not reuse an already-bound V1 partition.

## Scan And Storage

- Use `POST /clairveil/privacy/v1/privacy_scan` with explicit `AUDIT_V2`. Feed version and payload
  version differ. There is no V1/event/log fallback.
- Validate protobuf JSON, envelope kinds, indices, summary/output/audit identities, disclosure framing
  and public digests. Per-output audit ECIES is absent in V2. Deposit/change disclosure fields are
  empty sentinels; withdraw has zero outputs.
- Publish notes only after collecting every output of an event. Persist partial summaries/outputs
  and batch self-view state with the cursor. Restored fragments must match that cursor; corruption
  fails instead of guessing a rewind. Owned checkpoint buffers prevent external mutation.
- Recovery binds owner, commitment, asset field and index-bound view tag. Decryption is not inclusion
  or spending authority. Unknown asset metadata remains a field identity. Inventory filtering matches
  the canonical field and resolves a requested denom without changing the commitment. Registry lookup
  remains separately available.
- Refresh all tracked nullifiers at the snapshot, even on empty incremental scans. Only explicit
  Boolean `used: false` establishes `VERIFIED_UNSPENT`. Missing, duplicate, malformed or failed checks
  become `UNKNOWN` in the balance. A persisted spend stays blocked even if the node reports unused. Cancellation propagates. See [account-scoped caching and checkpoint revisions](WALLET_REFRESH.md).
- Atomically commit notes, statuses, spent evidence, cursor, validation snapshot and exact V2 scope.
  Compare the expected old cursor in that transaction. Failure must leave everything unchanged.
  The reference in-memory store follows this contract; custom Room/SQL stores must also implement it.
- Row v3 reload demotes cached unspent status and omits Merkle paths. Inventory returns freshly assessed rows without advancing the checkpoint; a scan persists the statuses and reconciles without replaying genesis. Missing/corrupt checkpoints, inventory completeness and reorg recovery
  still require a host-verified checkpoint/backfill and reservation/submission-journal policy.

Encrypted storage, cross-process transactions/locking, recovery UX, reserve balances, asset display
metadata and ordinary signing remain host responsibilities. The row codec is plaintext.

## Secret ownership

`ShieldedAddress` holds public keys. `PrivacyMaterial` owns the root, spend, view and disclosure secrets; a material copy owns independent buffers. Close material and its source `RootSeed` when finished. `useBytes` clears its temporary copy even on failure. Wipe arrays exported to the app after use, and avoid `exportHex()`: a JVM string cannot be wiped. Never log root signatures, decrypted notes or witnesses.

`rootFingerprint` is `SHA256("clairveil.root-fingerprint.v1" || seed)`, a local identifier. It is not a backup, chain identity or encryption key. The deposit recovery AES key is `SHA256(seed)`: never log or expose it as an identifier. Keep old indexes private when [migrating wallet data](WALLET_RECOVERY.md).

JVM strings, immutable numbers and runtime copies cannot be reliably erased. Use a reviewed secret backend for production private-key operations.

## Fixtures

`privacy_runtime_v2_go_v0_6_1.json` uses tagged Go protobuf JSON/binary marshal, key/PoP APIs and the
public Go key-record parser. It covers genesis/scheduled/max-uint64 keys and synthetic deposit,
split transfer/batch and zero-output withdraw feed responses with Go recovery ciphertexts.
These are offline contract fixtures, not executed transactions or valid transaction proof fixtures.

```sh
bash tools/generate-runtime-fixture.sh /path/to/clairveil
```

The generator emits JSON to stdout from an isolated tag extraction without modifying upstream.
Ciphertext regeneration is randomized. Tests cover cross-language bytes, routes/headers, invalid
pins/PoP, uint64 epochs, partial restart, failed commit, checkpoint mutation, spent repair,
unavailable evidence, cancellation, rotation and secret lifecycle.
