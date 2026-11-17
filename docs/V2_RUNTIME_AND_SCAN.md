# V2 Runtime And Note Synchronization

## Scope

Reference: Clairveil `v0.6.1`, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`.
`operation.ClairveilV2Reader` shares one read pipeline between Cosmos and EVM. It depends on
`core.query.ClairveilV2ReadQueries`, `V2RuntimeSource`, `V2NoteRecoveryProvider` and `ClairveilNoteStore`,
not a signer, prover, broadcaster, database engine or hardcoded network. REST adapters live in `query`.

This is the shared read pipeline of the default [wallet API](WALLET_API.md).
Use `ClairveilWalletReader.open(...).refreshBalance(asset)` for a wallet screen, or call the same method on an existing spending wallet. One refresh loads one runtime, resumes the cursor, and queries each newly encountered nullifier at most once at that height. It does not issue a second latest-height inventory request. Partial discovery or missing spent evidence never becomes a numeric available total. Only a reader attached to the same reservation store and persistent index key can report `available`.
V1 writers/codecs and scan fallbacks are removed. Cosmos V2 writes and the explicit downstream EVM V2 adapter
use the same runtime and reservation boundary. Local Cosmos node/Prover execution is covered by the
[opt-in E2E harness](COSMOS_V2_LOCAL_E2E.md). Reviewed native secret arithmetic and physical-device E2E remain open.

## Trusted Runtime

`V2RuntimeTrust` takes independently authenticated chain ID, genesis nonce, initial height and exact
typed circuit identity. Never bootstrap trust pins from the same unauthenticated query response.
The host supplies endpoints. `ClairveilV2RuntimeLoader` checks the observed chain ID first, then:

| Request | Rule |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | Select committed `state_height` |
| `GET /clairveil/privacy/v2/audit/key_schedule` | Same height |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | Same height, active epoch |
| Existing `circuit_config` / `disclosure_config` | Cross-check pins, V2 contract and node readiness |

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
In this tag the manifest flag is not V2 proving readiness and must not disable independently validated local VKs.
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
reservation reconciliation. Advanced read-only consumers can still use `ClairveilV2Reader` directly.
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
  become `UNKNOWN`; known spent stays spent. Cancellation propagates.
- Atomically commit notes, statuses, spent evidence, cursor, validation snapshot and exact V2 scope.
  Compare the expected old cursor in that transaction. Failure must leave everything unchanged.
  The reference in-memory store follows this contract; custom Room/SQL stores must also implement it.
- Row v3 reload demotes cached unspent status and omits Merkle paths. Fresh inventory restores status
  without replaying genesis. Missing/corrupt checkpoints, inventory completeness and reorg recovery
  still require a host-verified checkpoint/backfill and reservation/submission-journal policy.

Encrypted storage, cross-process transactions/locking, recovery UX, reserve balances, asset display
metadata and ordinary signing remain host responsibilities. The row codec is plaintext.

## Secret Lifecycle And Migration

`ShieldedAddress` now contains public keys only. `PrivacyMaterial` requires an explicit root seed,
owns separate `SecretBytes32` root/spend/view/disclosure buffers and has no implicit zero seed.
Explicit material copies own independent secret buffers. V2 deposit recovery uses `V2NoteCipher`, with no
legacy decoder or implicit default seed. Root signatures are not retained in account wrapper DTOs.

`SecretBytes32`, material and the exact-32-byte `RootSeed` support redacted logging and `close()`.
`useBytes` wipes temporary copies on success/failure. Exported arrays belong to the caller;
`exportHex()` deliberately creates a non-erasable String. Account root signatures/prover exports are
sensitive too. Never log or transmit these to untrusted services.

SDK-only `rootFingerprint` now hashes `clairveil.root-fingerprint.v1 || seed`, separating it from
the deposit AES key `SHA256(seed)`. It is not a chain identity, backup or encryption key. Migrate
host metadata indexed by old fingerprints. Old values were sensitive; this change cannot undo exposure.

Owned AES/KDF keys and plaintext are cleared where possible. JVM BigInteger, Strings, JIT/GC/provider
copies and exported data cannot be reliably erased. Scalar arithmetic remains variable-time.
This reduces exposure; it is not secure-memory, constant-time or full production-readiness assurance.

## Fixtures

`privacy_runtime_v2_go_v0_6_1.json` uses tagged Go protobuf JSON/binary marshal, key/PoP APIs and the
public Go key-record parser. It covers genesis/scheduled/max-uint64 keys and synthetic deposit,
split transfer/batch and zero-output withdraw feed responses with Go recovery ciphertexts.
These are offline contract fixtures, not executed transactions or valid transaction proof fixtures.
The existing note/disclosure vectors and four audit KATs remain unchanged.

```sh
bash tools/generate-runtime-fixture.sh /path/to/clairveil
```

The generator emits JSON to stdout from an isolated tag extraction without modifying upstream.
Ciphertext regeneration is randomized. Tests cover cross-language bytes, routes/headers, invalid
pins/PoP, uint64 epochs, partial restart, failed commit, checkpoint mutation, spent repair,
unavailable evidence, cancellation, rotation and secret lifecycle.
