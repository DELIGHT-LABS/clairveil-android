# How the wallet finds its notes

[한국어](V2_RUNTIME_AND_SCAN_KR.md) · [Wallet guide](WALLET_API.md) · [Storage and recovery](WALLET_RECOVERY.md)

`refreshBalance(asset)` resumes from the saved scan cursor and checks nullifiers (spend markers)
at the same committed height. It reports `available` only after discovery and verification
complete and with the account’s reservation index attached. Cosmos and EVM reads need neither a
signer nor a prover.

## Trusted Runtime

`V2RuntimeTrust` takes an independently authenticated chain ID, genesis nonce, initial height
and circuit identity. Do not derive trust pins from the response you are validating.
`ClairveilV2RuntimeLoader` verifies the chain ID before making these reads:

| Request | Rule |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | Select committed `state_height` |
| `GET /clairveil/privacy/v2/audit/key_schedule` | Same height |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | Same height, active epoch |
| `circuit_config` / `disclosure_config` | Cross-check the trusted circuits and V2 format |

With block identities, the HTTP adapter pins all reads to one committed block and checks it again
before caching. Without an existing anchor, a node that cannot provide a block identity may use
latest circuit/disclosure settings and height-pinned audit reads; this result is not cached.
Once pinned, a missing identity is `QUERY_UNAVAILABLE` and a conflicting hash is `INVALID_CURSOR`.
Neither falls back to latest.

Send `x-cosmos-block-height` for height-pinned requests. The HTTP transport requires the response
to echo the height in that header or `grpc-metadata-x-cosmos-block-height`; every value must agree.
Gateways must forward these headers. Custom transports must support pinned reads rather than
falling back to latest. Scan and nullifier bodies have no `state_height`.

The key record is exactly 261 bytes. Validation checks identity bytes, key ID, subgroup, store
prefix, epoch, activation, origin and Schnorr proof of possession. Epochs use full uint64
(`BigInteger`); heights and scan sequences must fit a nonnegative signed `Long`. Proof of possession
does not verify governance authorization or inclusion. Use a trusted query provider; the SDK does
not verify light-client or storage proofs.

`schedule.halted` blocks new spends, not read-only recovery. `manifestAvailable` is diagnostic;
it does not gate independently verified local keys. Historical scan keys need not match the active epoch.

For `CommitmentPathsAtRoot`, `snapshotHeight` is the root creation height, not the query block height.
The wallet lets the node resolve it by passing zero and pins `stateHeight` separately. A custom
adapter must accept the nullable `stateHeight` and must not reject an unchanged root after an idle block.

## Integration

```kotlin
val wallet = client.wallet(network, material, storage, proving)
var progress = wallet.synchronize(maxPages = 20)
while (progress.hasMore) progress = wallet.synchronize(maxPages = 20)
val inventory = wallet.inventory(asset)
```

Use `ClairveilV2Reader` directly for read-only integration. Do not reuse a V1 storage partition.

## Scan And Storage

- Use `POST /clairveil/privacy/v1/privacy_scan` with `AUDIT_V2`. The route version is not the
  payload version. There is no V1 or event-log fallback.
- Publish notes only when all outputs of an event arrive. Persist partial summaries, outputs
  and batch self-view state with the cursor. A restored fragment must match that cursor.
- Decryption is not proof of inclusion. Recovery binds the owner, commitment, asset field and
  index-bound view tag. Unknown assets retain their field identity; resolving a denomination
  does not change the commitment.
- Recheck all tracked nullifiers at the snapshot, even on an empty scan. Only a Boolean
  `used: false` establishes `VERIFIED_UNSPENT`. Missing, duplicate, malformed or failed checks
  leave the balance unknown. A persisted spend stays blocked. Cancellation propagates.
- Commit notes, statuses, spent evidence, cursor, validation snapshot and exact V2 scope
  together. In the same transaction compare the expected cursor and, for versioned stores,
  revision. A failed commit leaves everything unchanged.
- `inventory` checks known notes without advancing the cursor. Persist changes with a scan;
  use a verified checkpoint to recover from corruption or a reorg. See
  [checkpoint revisions and migration](WALLET_REFRESH.md) and the [row codec](V2_NOTES_AUDIT_DISCLOSURE.md).

## Secret ownership

`ShieldedAddress` contains public keys. Close each `PrivacyMaterial` and `RootSeed` when finished.
`useBytes` clears its temporary copy; wipe exported arrays yourself and avoid `exportHex()`.
Never log root signatures, decrypted notes or witnesses.

`rootFingerprint` is a local identifier, `SHA256("clairveil.root-fingerprint.v1" || seed)`.
Do not expose `SHA256(seed)` as an identifier: it is the deposit recovery AES key.

JVM strings, immutable numbers and runtime copies cannot be reliably erased. Use a reviewed
cryptographic backend for production private-key operations.
