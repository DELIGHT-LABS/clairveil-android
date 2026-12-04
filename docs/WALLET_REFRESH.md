# Balance refresh and recoverable approvals

[한국어](WALLET_REFRESH_KR.md) · [Wallet setup](WALLET_API.md)

## Balance and amount entry

Follow the [balance and preview example](WALLET_API.md#2-show-a-balance). For encrypted v3 storage, reuse `ScopedNoteRecordCodec(scope)` per unlocked network, pool, format and shielded account. Use `codec::decode` and `codec::encode`, and close the codec on lock. Cached notes are not fresh evidence of spendability.

## Submit one approved step at a time

Get consent before the first prover request and review each step before signing. For a transfer, replace both `prepareWithdrawStep` calls with `prepareTransferStep` and pass the same approved payment and disclosure options. Your app provides the journal, relay and approval UI.

```kotlin
var parentId: String? = null
var step = wallet.prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
while (true) {
    val previous = step
    val continueAfterHelper = previous.use { approved ->
        if (!reviewBeforeSigning(approved)) return@use false
        // Persist the intent, parent and helper effects before submission.
        val recovery = approved.helperEffects?.let(ClairveilHelperEffectsCodec::encode)
        journal.saveApproved(parentId, approved.operationId, intent, expectedEvent(approved), recovery)
        if (approved.canRelay) {
            val id = journal.saveRelayIntent(approved.operationId, payer, expectedEvent(approved), callDigest(approved))
            val bytes = AuditWithdrawV2Artifact.encode(approved.handoff(), asset, accountPrefix)
            try { relay.deliver(id, bytes) } finally { bytes.fill(0) }
            return@use false // Export is not a receipt.
        }
        // beforeBroadcast records the expected signed hash.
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

Store helper effects in an encrypted, authenticated journal. Before `handoff()`, save the expected event, fee payer, call digest and a stable relay ID; use that ID for submission and lookup. The example requires an authenticated relay that accepts `audit-withdraw-v2`. Handoff or a timeout does not return signing authority.

`prepareAfterHelper` waits for the original inputs to be spent and the expected owned outputs, including zero-value notes, to be available. Prepare on the callback's wallet; it does not sign. Apply the network's confirmation policy before marking an included transaction final.

## Resume after interruption

1. If the next step was already submitted or handed off, look it up by the original hash or relay ID. Do not re-sign or resend.
2. Otherwise, read the parent's effects and expected signed hash from the **same authenticated intent**. Decode the effects with `ClairveilHelperEffectsCodec.decode(bytes)` and match the saved action with `ClairveilHelperEffectsCodec.requireAction(effects, savedAction)`. Independently verify the receipt: EVM needs matching successful execution and contract/event; Cosmos needs a matching committed transaction, success code and message/events. A hash and height alone are not a receipt.
3. On the original unlocked account, call `wallet.prepareAfterHelper(effects, expectedTxHash, verifiedReceipt) { prepareWithdrawStep(...) }` with the approved parameters. Link the returned step to its parent and ask for a new approval. For `null` or unavailable data, retry observation with a limit, not submission. If another device spent the output, reconcile the original operation.

Use `ClairveilReceiptProjection.walletView(snapshot).isReflected(scope to asset, receiptHeight, spentInputs, ownedOutputs)` to check whether a verified receipt is reflected. Get `ownedOutputs` with `step.ownedOutputCommitments(shieldedAddress)` before submission. An output spent on another device can be reflected without being available for the next step.

## Upgrading persisted scans

With `VersionedPrivacyScanStore`, write notes, cursor (including partial events), observed height, block ID and revision atomically. Compare the cursor and revision on write; advance the revision on inventory writes and rollbacks.

- `STORAGE_MIGRATION_REQUIRED`: do not attach a new block hash to an old cursor. Rebuild separately from a verified checkpoint, or from genesis if none exists. Replace only if the original revision is unchanged; keep reservations and unresolved submissions.
- `QUERY_UNAVAILABLE`: wait or use a trusted node with the required history. Do not reset the cursor.
- `INVALID_CURSOR`: stop spending from the conflicting snapshot and rebuild from a verified ancestor.

Reservations apply to one device. Recheck inputs before submission and reconcile concurrent spends against the chain. [Storage and recovery](WALLET_RECOVERY.md)
