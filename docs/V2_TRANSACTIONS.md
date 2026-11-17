# V2 Transactions

Reference: Clairveil v0.6.1, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`.
V2 is the only SDK execution path. Start with [wallet integration](WALLET_API.md), not manual layer assembly.

## Shared Workflow

`ClairveilWallet` selects verified-unspent inputs, fetches a single-root/snapshot path set, constructs notes and
Disclosure, creates immutable audit intent/PI23, reserves all spend inputs atomically, obtains a trusted proof and
uses the bundled verifier. The backend's output must match the requested payment/Disclosure settings.
Output blindings and witness/preparation buffers are closed after the attempt; public effects remain immutable.

`ClairveilV2OperationPreparer` is the shared lower-level spend lifecycle, not a second public planner.
`ClairveilV2Submitter` receives only the verified effect and submission observer.
The app does not build separate Cosmos/EVM witness or reservation flows.

## Message Binding

Cosmos uses only `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer` and `MsgBatchTransfer`.
Creator is the actual signer. Deposit principal must equal creator; withdrawal recipient remains its proof principal
while a relayer may be creator. Amount/asset/nullifiers/outputs/audit authorization cannot be overridden.
EVM applies the same rules through a reviewed [deployment-specific V2 adapter](EVM_PRECOMPILE.md).

Fee/gas, nonce coordination, approval UI and custody remain host-owned.
The wire fixture compares all four Go message bodies and Cosmos signing frames exactly.
Actual Groth16 proofs are tested separately from synthetic codec/lifecycle frames.

## Lifecycle

```text
trusted runtime + explicit unspent evidence + snapshot paths
  -> atomic Reserved / Proving for every input
  -> witness + one trusted prover + exact binding + local Groth16 verification
  -> fresh unspent/namespace check -> atomic ProofReady
  -> host approval for this one transaction
  -> signer/chain/expiry/namespace/unspent recheck
  -> durable signed-byte fingerprint and expected transaction hash
  -> one external broadcast -> durable acceptance before receipt polling
  -> matching committed receipt
  -> scan/nullifier reconciliation -> ConfirmedSpent
```

Missing/extra/duplicate/unknown/failed nullifier responses are never spend permission.
Fresh checks do not eliminate changes before inclusion; consensus validates the final execution again.

Before-broadcast failure and external uncertainty are different. A lease/owner/token-safe operation transition
cannot release another worker's notes or partially mark a multi-input operation.
An ambiguous broadcast keeps transaction identity and blocks retry. Restart restores evidence, not an old handle.
Success alone never manufactures a note or marks it spent.

## Helpers and Relay

Each `prepareTransferStep`/`prepareWithdrawStep` returns one explicit action. Zero-note deposit, self-merge and
exact-note self-transfer are user-paid; the SDK does not run an auto-sign loop. Confirm, scan and explicitly prepare again.
Batch creates one bounded batch proof and does not fall back to multiple transfers.

Only a final withdrawal prepared for relay permits `handoff()`. It records export after fresh checks and consumes
local submit/discard authority. It preserves recipient and does not send a note to the fee payer.
An authenticated relay service and safe untrusted-request import belong to the service integration, not this SDK.

## Persistence

Normal setup supplies `ClairveilStorage`: atomic note/checkpoint store, durable reservation store, persistent
private lookup-index key and durable submission observers. See the [wallet contract](WALLET_API.md).
`AuditReservationBinding` records public network/key/epoch/manifest/expiry metadata for recovery, never secrets.
The payload hash is an Android journal identifier over artifact identity and final PI23, not the chain tx hash.

Read-only recovery remains possible when halted. The node's `manifest_available` flag is not a gate for independently
validated local V2 artifacts. Old V1 state must remain separately isolated and is not automatically migrated.
