# Store and recover wallet state

[한국어](WALLET_RECOVERY_KR.md) · [Wallet guide](WALLET_API.md)

Neither a receipt nor cached `spent = false` proves a note is spendable. Check fresh chain evidence and local reservations.

## What the app persists

| Store | Required behavior |
| --- | --- |
| [Notes and cursor](../app/src/main/java/io/clairveil/sample/data/SqliteNoteStore.kt) | Encrypt private data and isolate by account, network and pool. Commit notes, partial scan data and cursor together. |
| [Reservations](../app/src/main/java/io/clairveil/sample/data/SqliteReservationStore.kt) | Share one index between the reader and spender. Reserve or release all inputs atomically. Store its stable private key (at least 32 bytes) outside the DB. If lost, restore it or reconcile existing reservations before replacing it. |
| [Submission journal](../app/src/main/java/io/clairveil/sample/data/SampleJournal.kt) | At `journal.open(record)`, persist `operationId`, `payloadHash`, `action`, `expiresAtUnix` and `canRelay`. Before broadcasting, record the signed-byte fingerprint and expected chain hash in `beforeBroadcast`. In `accepted`, record the hash returned by the node before polling. |

The intent's `payloadHash` is not the chain transaction hash. Keep decrypted notes, witnesses, root signatures, blinding values and approval objects out of the journal.

## After restart

- **Known asset:** call `refreshBalance(asset, maxPages = 20)` to resume the saved cursor.
- **Discover all assets:** call `synchronize(maxPages = 20)` until `hasMore` is false, then call `knownNotes()`. The scan updates local storage; `knownNotes()` alone does not discover new payments.
- **Submit or relay timed out:** reconcile receipts and spend markers using the original hash or relay ID. Keep inputs reserved until the result is known. Do not re-sign or resend. Discarding the local handle does not cancel a relay handoff.
- **Account or network changed:** cancel in-flight work, discard old results, close sensitive material and open the matching partition.

With `directRevert` from a verified **direct** receipt, call `reader.refreshBalance(asset).releaseRevertedInputs(reservations, operationId, directRevert)` using the original account's store. The chain and signed hash must match, and every reserved input must be freshly verified unspent at or above the receipt height. A timeout or reverted relay attempt does not revoke an exported proof.

## Upgrading from older formats

Keep V1 notes, cursors and pending submissions separate from V2. Use a new V2 partition with authenticated network and artifact settings. Reconcile old submissions and reservations before retiring a store or replacing its index key. For existing V2 checkpoints, see [scan migration](WALLET_REFRESH.md#upgrading-persisted-scans).

[Query and storage requirements](V2_RUNTIME_AND_SCAN.md) · [Transaction lifecycle](V2_TRANSACTIONS.md)
