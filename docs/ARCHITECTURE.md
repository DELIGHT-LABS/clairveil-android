# Architecture

## Responsibilities

```text
Host wallet
  keys / approval / encrypted DB / durable journal / fee policy / relay service
       |
Cosmos client or EVM client
       |
ClairveilWallet (also a ClairveilWalletReader)
  refreshBalance / prepare one transaction
       |
Shared V2 runtime + scan + selection + reservation + proof preparation
       |
Trusted secret backend -> one trusted prover -> bundled Groth16 verification
       |
Verified immutable public effect
       |
Cosmos V2 submitter OR reviewed EVM V2 ABI submitter
       |
Host chain signer -> durable attempt -> broadcast -> durable acceptance
       |
Validated scan/nullifier evidence -> reconciliation
```

The Android artifact is a wallet SDK, not a DApp, custody daemon, database product or generic chain wallet.
For read-only surfaces, `ClairveilWalletReader.open` enters the shared scan pipeline directly, without a chain signer, proof backend or ABI. Advanced consumers still have `synchronize` and `inventory`. A prepared intent is journaled separately from the signed broadcast attempt.
No background signing, network-specific endpoint, default chain ID, relay server or automatic transaction loop is provided.

## Layers

- `core`: current note/amount/address/disclosure/audit formats and public proof contracts.
- `query`: transport-independent read contract, REST decoder and authenticated runtime loading.
- `storage`: atomic V2 scan/checkpoint interface and strict version-3 plaintext row codec; encryption is host-owned.
- `reservation`: atomic multi-input lifecycle, leases, broadcast identity and conservative recovery.
- `prover`: exact witness/HTTP contract, independent artifact pins and native public-data verification.
- `operation`: shared V2 proof-ready/submission/handoff lifecycle.
- `wallet`: app API and internal assembly/selection; neither chain adapter owns another planner.
- `cosmos` / `evm`: chain-specific encoding, simulation, signing and receipt contracts only.

There is one V2 execution path. V1 writers, codecs, proof routes and event/log scanning fallbacks are removed.
Current versioned hash domains and cursor/circuit identifiers remain byte-for-byte compatible with v0.6.1.

## Safety Boundaries

A successful query is evidence from the configured trusted provider, not a light-client proof.
Runtime pins cover chain/genesis/circuit identity and audit-key schedule/PoP. Spend preparation refreshes verified
unspent status and paths at a fixed snapshot, reserves all inputs atomically, fixes effects, builds a witness and
locally verifies the returned proof under pinned VKs/PI23. Halt, expiry, rotation and namespace drift are rechecked.

The secret backend cannot silently change requested note amount/asset/recipient/memo or output Disclosure policy.
Only public VK, public witness and proof cross the bundled verifier JNI boundary.
The development JVM secret backend is not constant-time and is never selected implicitly.

Each prepared handle represents one transaction. Helpers require the user's signer; only final withdrawal permits
relay handoff. Before external broadcast, store signed-byte identity/expected hash; store acceptance before polling.
Unknown outcomes retain reservations until reconciliation. No receipt adds local notes or marks them spent by itself.

## App API

See [wallet integration](WALLET_API.md). The normal path is `client.wallet(...)`, `synchronize()`,
`prepare*()`, inspect/approve, `submit()` or `discard()`.
Advanced ports are retained without weakening the normal path's mandatory local verifier.

## Boundaries and Status

One module/AAR remains. `verifySdkBoundaries` compiles shared sources and each chain separately.
Core cannot depend on wallet/prover/chain layers, and one chain cannot depend on the other.
A future extraction can relocate these boundaries without changing the app workflow.

Cosmos V2 is encoded here. EVM requires an authenticated downstream V2 ABI adapter, not the old V1 ABI.
Production private-memory/native arithmetic, live chain/prover E2E and a relay service remain separate work.
[Validation](VALIDATION_SUMMARY.md) distinguishes real proof tests from lifecycle mocks and live evidence.
