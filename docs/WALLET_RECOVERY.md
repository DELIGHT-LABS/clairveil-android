# Store and recover wallet state

[한국어](WALLET_RECOVERY_KR.md) · [Wallet guide](WALLET_API.md)

A note is an encrypted payment to a shielded account. A **nullifier** is the chain's marker that a note has been spent. A **reservation** is only a local lock while a transaction is in progress. Neither a receipt nor a cached `spent = false` proves a note is spendable.

## What the app persists

| Store | Required behavior |
| --- | --- |
| [Notes and cursor](../app/src/main/java/io/clairveil/sample/data/SqliteNoteStore.kt) | Isolate by account, network and pool. Commit recovered notes, partial scan data and cursor together; never advance the cursor ahead of the notes. Encrypt private data. |
| [Reservations](../app/src/main/java/io/clairveil/sample/data/SqliteReservationStore.kt) | Reserve or release all inputs of an operation atomically. Share the same index with the reader and spender. Keep its stable private key (at least 32 bytes) separate from the DB. If lost, restore or reconcile; do not silently generate a new key over the old DB. |
| [Submission journal](../app/src/main/java/io/clairveil/sample/data/SampleJournal.kt) | In `journal.open(record)`, persist `operationId`, `payloadHash`, `action`, `expiresAtUnix` and `canRelay`. The observer's `beforeBroadcast` records the signed-byte fingerprint and expected chain hash before network I/O. `accepted` records the returned hash before receipt polling. |

The intent hash is not the chain transaction hash. Do not journal decrypted notes, witnesses, root signatures, blinding values or approval objects. The SDK borrows host stores and account material; your app controls their lifetime. An in-memory store is for disposable tests only.

## After restart

- **Known asset:** call `refreshBalance(asset, maxPages = 20)` again. It resumes from the stored cursor and checks nullifiers at a committed height; ordinary restarts do not require a genesis scan.
- **Unknown assets:** call `synchronize(maxPages = …)` in bounded batches until `hasMore` is false, then `knownNotes()` across assets. `knownNotes` rechecks known notes but does not discover new payments. A read-only scan still writes to local storage.
- **Submit or relay timed out:** look up the existing hash or relay operation ID, then reconcile against receipts and nullifiers. Keep inputs reserved while the outcome is unknown. Do not re-sign, resend or treat restart as approval. A final relay export cannot be cancelled by discarding the local handle.
- **Switching accounts or networks:** stop in-flight work, close owned sensitive material and reopen the correct partition. Never use another account's cursor, reservation index or submission records.

When a **direct** receipt provides `directRevert`, pass it to `reader.refreshBalance(asset).releaseRevertedInputs(reservations, operationId, directRevert)`. Use the original account's reservation store. The SDK checks the chain, receipt height, signed hash and fresh unspent evidence for **every** reserved input. It releases the whole operation or none of it. Do not construct revert evidence from a timeout or a relay response; even one reverted relay attempt cannot revoke an exported proof.

## Upgrading from older formats

Keep V1 notes, cursors and unresolved journals separate. This SDK does not migrate funds by relabeling rows or by interpreting V1 ciphertext as V2. Use a new V2 partition with authenticated network and artifact settings; reconcile old operations before retiring their stores. When replacing a custom V2 reservation manager, reconcile the old owner and index-key namespace first.

For exact query and storage behavior see [runtime and scan](V2_RUNTIME_AND_SCAN.md), [note formats](V2_NOTES_AUDIT_DISCLOSURE.md) and the [transaction lifecycle](V2_TRANSACTIONS.md).
