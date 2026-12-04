# Balance refresh and recoverable approvals

[한국어](WALLET_REFRESH_KR.md) · [Wallet setup](WALLET_API.md)

These examples target Android SDK `0.2.0`. To try them before the JitPack build is available, [install from this checkout](DISTRIBUTION_AND_R8.md#install-from-a-checkout). Android `0.1.0` does not include `prepareAfterHelper`, `ScopedNoteRecordCodec` or `VersionedPrivacyScanStore`.

## Balance and amount entry

Show the last complete `available` for the unlocked account and asset; refresh in the background. Unknown is not zero. Resume incomplete scans from the saved cursor. Use `ClairveilPlanner.previewPreparation` on the cached note amounts to preview helpers, not to authorize a spend. Deposit does not require a shielded inventory.

Share one note store and reservation index between balance and spend screens. For encrypted v3 rows, reuse one `ScopedNoteRecordCodec(scope)` per unlocked partition (`codec::decode` and `codec::encode`). A hit reuses the validated note, **not** its spent status, reservation or path. Scope by network, pool, format and shielded account, not by passkey label. On account change or lock, invalidate in-flight results, cancel work and close the codec and key material.

## Submit one approved step at a time

The example withdraws to a public address. The same loop works for a transfer: use `prepareTransferStep` with the approved payment and disclosure options in both places. Obtain consent before the first prover request; review the action, amount, recipients, fee payer, fee and expiry **for each signature**. The journal, relay and UI functions below belong to the app.

```kotlin
var parentId: String? = null
var step = wallet.prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
while (true) {
    val previous = step
    val continueAfterHelper = previous.use { approved ->
        if (!reviewBeforeSigning(approved)) return@use false
        // Durable: link the approved intent, parent and ordered helper effects before submission.
        val recovery = approved.helperEffects?.let(ClairveilHelperEffectsCodec::encode)
        journal.saveApproved(parentId, approved.operationId, intent, expectedEvent(approved), recovery)
        if (approved.canRelay) {
            val id = journal.saveRelayIntent(approved.operationId, payer, expectedEvent(approved), callDigest(approved))
            val bytes = AuditWithdrawV2Artifact.encode(approved.handoff(), asset, accountPrefix)
            try { relay.deliver(id, bytes) } finally { bytes.fill(0) }
            return@use false // Export is not a receipt.
        }
        // The submission observer persists the expected signed hash in beforeBroadcast.
        val included = approved.submit()
        journal.saveIncluded(approved.operationId, included)
        approved.requiresAnotherStep
    }
    if (!continueAfterHelper) return
    parentId = previous.operationId
    step = wallet.prepareAfterHelper(previous) {
        prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
    } ?: return showPending(previous.operationId)
}
```

Store the codec bytes in the wallet's encrypted, authenticated journal; the codec is not encryption. On restart, use `ClairveilHelperEffectsCodec.decode(bytes)` and check the stored action with `ClairveilHelperEffectsCodec.requireAction(effects, savedAction)`. An unreadable record is not permission to resubmit.

`saveRelayIntent` must durably return the **same** request ID for the same intent; use it for submission and lookup. Only use the shown encoding if the relay accepts `audit-withdraw-v2`. Helpers are user-paid; only the final withdrawal can be sponsored.

A successful SDK adapter receipt establishes matching execution and inclusion, not every network's finality policy. Apply the deployment's confirmation policy before marking a payment final. Refresh history separately. The helper callback uses its own receiver and waits for the original inputs to be consumed and the expected owned outputs (including zero) to be available. It never signs the next step. A block-capable node and recoverable envelopes can avoid wallet-wide discovery; old journals or a missing companion may still require a scan.

## Resume after interruption

For an already verified receipt, `ClairveilReceiptProjection.walletView(snapshot).isReflected(scope to asset, receiptHeight, spentInputs, ownedOutputs)` checks whether the snapshot accounts for it. Derive `ownedOutputs` using `step.ownedOutputCommitments(shieldedAddress)` before submission. An output later spent on another device still counts as observed; only `prepareAfterHelper` checks whether it can fund the next step.

1. Check for a child that already has a broadcast attempt or relay handoff. Reconcile **that child** by its original hash or relay ID. Never re-sign because an acknowledgement is missing.
2. Otherwise, load the parent's effects and expected signed transaction hash from the **same authenticated intent**. Independently verify that transaction against the expected effect: on EVM, require the matching successful receipt and expected contract/event; on Cosmos, require the matching committed transaction, success code and expected message/events. A displayed hash and height are not a receipt.
3. Call `wallet.prepareAfterHelper(effects, expectedTxHash, verifiedReceipt) { prepareWithdrawStep(...) }` on the original unlocked account. Use the approved parameters and the callback receiver. Review the returned step separately, recording its parent as above. A `null` result or unavailable query is not permission to repeat the helper. Retry observation with a limit; if another device spent the output, reconcile the original operation.

## Upgrading persisted scans

With `VersionedPrivacyScanStore`, persist the revision, cursor (including partial events), observed height, block identity and note updates atomically. Compare both revision and cursor on write; change the revision on all inventory writes and rollbacks.

- `STORAGE_MIGRATION_REQUIRED`: an existing cursor has no block identity and the node now supplies one. Do **not** attach today's hash to that cursor. Rebuild in a separate partition from an independently verified checkpoint, or from genesis if none survives. Publish only if the original revision is unchanged. Keep reservations and unresolved submission records.
- `QUERY_UNAVAILABLE`: a required block cannot be read. Wait or use a trusted node with the necessary history; do not reset the cursor.
- `INVALID_CURSOR`: the block hash conflicts. Stop spending on that snapshot and rebuild from a verified ancestor. A lagging node or a timeout is not evidence of a fork.

Local reservations cannot lock another device's notes. A fresh pre-submit check is still necessary and the chain decides which spend succeeds. [Storage and recovery](WALLET_RECOVERY.md)
