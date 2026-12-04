# V2 Transactions

[한국어](V2_TRANSACTIONS_KR.md) · [Wallet integration](WALLET_API.md)

The wallet prepares one proof-bound transaction per approval. Cosmos and EVM share note selection, reservations and proof verification.

## Shared Workflow

`ClairveilWallet` selects verified-unspent notes, checks their paths against one root, reserves the
inputs together and locally verifies a proof for the requested payment and Disclosure. Get consent
before sending private inputs to the prover. The chain-specific `ClairveilV2Submitter` receives the
verified effects and a submission observer.

## Message Binding

Cosmos uses only `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer` and `MsgBatchTransfer`.
Creator is the actual signer. Deposit principal must equal creator; withdrawal recipient remains its proof principal
while a relayer may be creator. Amount/asset/nullifiers/outputs/audit authorization cannot be overridden.
EVM applies the same rules through a reviewed [deployment-specific V2 adapter](EVM_PRECOMPILE.md).

## Lifecycle

1. Review and approve one prepared transaction. Missing, extra, duplicate or failed nullifier
   responses never authorize a spend. Fresh checks cannot prevent another device from spending first.
2. Persist the expected signed hash before broadcast and node acceptance before receipt polling.
   A submitter must return the matching successful committed transaction, not just acceptance.
3. Reconcile notes and reservations with the scan and nullifiers. A receipt alone does not credit a
   note. If broadcast is uncertain, keep inputs reserved and look up the original hash instead of
   signing again. A restart restores the journal, not the prepared transaction.

## Helpers and Relay

Each `prepareTransferStep` or `prepareWithdrawStep` returns one action. Zero-note deposits, merges
and exact-note self-transfers are user-paid. After a confirmed helper, use `prepareAfterHelper`
to [prepare the next step for separate approval](WALLET_REFRESH.md#submit-one-approved-step-at-a-time).
Batch uses one bounded proof; it does not fall back to several transfers.

Only a final withdrawal prepared for relay permits `handoff()`. It consumes local submission and
discard authority while preserving the recipient. Send the proof, not the note, through an authenticated relay.

## Persistence

`ClairveilStorage` needs an atomic note/checkpoint store, durable reservations, a persistent
private lookup-index key and durable submission observers. Change reservations for all inputs
together and only for the owning operation. `AuditReservationBinding` records public
network/key/epoch/manifest/expiry metadata. The payload hash identifies the artifact and PI23 in
the journal; it is not the chain transaction hash. See [storage and recovery](WALLET_RECOVERY.md).
