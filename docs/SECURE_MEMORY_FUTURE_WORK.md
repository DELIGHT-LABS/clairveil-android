# Secure memory design

[한국어](SECURE_MEMORY_FUTURE_WORK_KR.md) · [Secret handling in the SDK](V2_RUNTIME_AND_SCAN.md#secret-ownership)

This is a design for a native secret session and an encrypted note vault. Neither is part of the SDK. The [bundled proof verifier](NATIVE_PROOF_VERIFICATION.md) works on public inputs only.

## Security boundary

| Data | Owner and handling |
| --- | --- |
| Chain data: public keys, commitments, published nullifiers, proofs and receipts | Kotlin models may hold these values. Associating them with a particular wallet is private metadata. |
| Wallet metadata: amount, memo, selected notes, balance and authentication assertions | Limit lifetime to the operation. Exclude from navigation arguments, saved UI state, analytics and crash reports. |
| Secrets: root and derived keys, note randomness, decrypted notes, disclosure plaintext and private witness | Keep inside a native session. Expose operation results or opaque references, not secret bytes, hex strings or serializable models. |
| Passkey and non-exportable Keystore keys | Remain with the provider. The host supplies authorization or signing results, never the keys. |

The goal is to limit copies and reliably clear memory owned by the SDK. It does not protect a compromised OS or erase data already copied into a provider, UI, crash dump or remote prover.

## Session and storage

- Keep public account data separate from an unlocked secret session. Derivation, private scalar arithmetic, note decryption and witness construction belong in the same native boundary; moving just the seed into a direct buffer is insufficient.
- Give Kotlin session-local handles rather than native pointers. Reject invalid, foreign and closed handles. Release temporary inputs on success, failure and cancellation. Closing a session must safely overwrite and free its buffers even when called twice.
- Let the host choose the database and key provider. Encrypt note contents and private indexes at rest, including journals and backups. Update notes, spend evidence and scan cursors atomically within one account and network.
- Define how the wallet recovers after vault-key invalidation and how it migrates plaintext records without writing new plaintext copies. Keep unresolved submissions and reservations until reconciliation.
- Separate authorization to open a note from background collection of public ciphertext. A passkey assertion is not a stable vault encryption key. Passkey and EIP-7702 authorization stay in the host wallet; scope a request to the domain, chain, account, operation digest and expiry.

## Implementation and verification

1. Specify handle ownership, error codes, key recovery and background-scan policy. Raw import, when unavoidable, must be one-shot; the caller clears its own input buffer.
2. Add the encrypted vault and native secret operations behind Kotlin interfaces. Pin the toolchain, define supported Android ABIs, and measure AAR size. Do not expose native addresses or secret values through JNI, logs or exceptions.
3. Test double close, use after close, concurrent calls, cancellation, restarts and interrupted migrations. Inspect persisted records, logs and release artifacts for plaintext. Use sanitizer and device tests for native memory; keep diagnostics out of release builds.
4. Verify that addresses, commitments, nullifiers, disclosures, proof inputs and transaction bytes match the Go and JS reference vectors on both chain adapters. A change in how secrets are owned must not change a user's wallet identity.
