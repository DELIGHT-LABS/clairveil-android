# Notes, audit and optional disclosure

[한국어](V2_NOTES_AUDIT_DISCLOSURE_KR.md) · [Wallet guide](WALLET_API.md)

| Record | Why it exists |
| --- | --- |
| Encrypted note | The receiving wallet finds and decrypts its payment during a scan. |
| Mandatory audit envelope | The protocol binds audit information to the active audit key. An app cannot disable this by selecting a private Disclosure policy. |
| User Disclosure | The sender chooses what payment information to reveal and to whom. Self-view can also let the sender inspect an output later. |

Cosmos and EVM share these Clairveil v0.6.1 Suite 2 formats.

## Wire Formats

| Data | Size | API |
| --- | ---: | --- |
| Note plaintext | 358 bytes | `V2NoteCodec` |
| User/full disclosure plaintext | 400 bytes | `V2DisclosureCodec` |
| Deposit recovery envelope | 406 bytes | `V2NoteCipher` |
| Transfer recovery envelope | 438 bytes | `V2NoteCipher` |
| User/self-view encrypted disclosure | 480 bytes | `V2DisclosureService` |
| Mandatory deposit audit envelope | 336 bytes | `AuditEnvelopeV2` |
| Mandatory withdraw audit envelope | 208 bytes | `AuditEnvelopeV2` |
| Mandatory transfer audit envelope | 560 bytes | `AuditEnvelopeV2` |
| Mandatory batch audit envelope | 5808 bytes | `AuditEnvelopeV2` |

`privacy-fixed-v2` uses binary version 2, 16-byte unsigned amounts, canonical BN254 Fr fields,
nonidentity prime-subgroup keys, UTF-8 memos up to 128 bytes and zero padding. Decoders reject
unknown domains or versions, reserved bits, trailing bytes, invalid points and noncanonical fields.

`V2NoteCipher.recover` checks the owner, expected commitment and transfer view tag bound to the
output index. Decryption does not establish inclusion or unspent status; see [scan validation](V2_RUNTIME_AND_SCAN.md).

## Output Preparation And Disclosure

`V2OutputBuilder` separates the public `V2OutputEffect` from private disclosure blindings.
Keep blindings out of storage and logs; disclose them only to the trusted prover with user
consent. Close the preparation after use.

Deposit and change omit all user and self-view fields. Change returns to the owner. Transfer
recipient and batch outputs require a full-disclosure digest; encrypted self-view is optional.
All-private user Disclosure omits target, digest and payload. Policies 1–7 select amount,
recipient and sender with bits 1, 2 and 4. Undisclosed fields are zero; the disclosed plaintext
always includes the asset. Public and recipient-encrypted modes use the same selected plaintext.
Full plaintext uses policy `0xffffffff` and bitmap 7.

Transfer and batch use different digest domains and field order. Pass `AuditKind` explicitly for
batch preparation or verification. `V2DisclosureService` checks plane, digest, commitment and
output index; it does not verify a proof, inclusion or the source’s identity.

`V2OutputEffects.encodeAux` and `auxDigest` use length prefixes and zero digest sentinels. Aux
excludes commitments, proof, audit envelope, creator and fee payer. PI23 binds commitments and
audit ciphertext roots separately; see [principal binding](V2_TRANSACTIONS.md#message-binding).

Use `TransferDisclosurePolicy.fromFields(amount, recipient, sender)` to choose fields and
`TransferDisclosureOptions.recipientEncrypted(policy, recipientAddress)` to use the recipient’s
encryption key. Use a separate target only when supplied explicitly. For validated scan outputs,
`ScannedPaymentDisclosure.from(output)` returns the declared mode and policy, or `null` if the
output is not a payment or its declaration is unsupported. `opensFor(material)` checks whether
the unlocked account can authenticate the encrypted payload.

## Mandatory Audit Suite 2

One Suite 2 envelope covers the entire transaction. Its ciphertext root is part of the proof's public inputs.

- `AuditKeyV2` validates a 64-byte public point and suite-bound key ID. `AuditContextV2`
  validates PI0..20, widths, kind, counts and key identity. The network digest binds chain ID,
  genesis nonce and circuit set `privacy-note-v1-u128-audit-field-v1`.
- `AuditPlaintext.fromNotes` makes the layout for each operation. Deposit carries asset,
  amount and recipient keys; withdraw carries asset and **input commitment**, not the withdrawal
  amount. Transfer carries input commitments and output amounts and keys; batch pads to 16 inputs
  and 32 outputs. It checks ownership, duplicates, conservation and uint128 totals where applicable.
- `AuditEnvelopeV2` checks version 2, suite 2, nonce, ephemeral point, canonical ciphertext fields
  and tag shape. `AuditAuthorizationV2` carries key ID, positive uint64 epoch and envelope.
  Structural validation is not authentication or proof verification.

Supply trusted `AuditEncryptionProvider` and `AuditDecryptionProvider` implementations. Encryption
uses a fresh scalar and nonce per attempt and cannot be rebound to another context. A provider
returning `AuditEncryption.fromProvider` is responsible for scalar validation; the public root
check does not verify the proof. `AuditFieldCipher.developmentJvm()` is variable-time; use a
reviewed constant-time implementation in production.

## Storage Contract

Use `StoredNoteRecordCodec` for `AUDIT_V2`. Its **row version 3** is separate from binary payload
version 2. Bind a dedicated partition first:

```kotlin
val scope = PrivacyNoteScope.auditV2(chainId, pool, material.shieldedAddress.encoded, genesisNonce)
store.bindScope(scope)
val record = StoredNote(
    chainId = chainId,
    commitment = core.noteCommitment(note),
    note = note,
    nullifier = core.nullifier(note),
    format = ClairveilNoteFormat.AUDIT_V2
)
val row = StoredNoteRecordCodec.encode(record, scope)
val restored = StoredNoteRecordCodec.decode(row, scope)
```

Use a trusted `genesisNonce`. Each row binds chain, pool, owner, network digest and payload
version. Decoding rechecks commitment, optional nullifier, asset and ownership and rejects
unknown fields. The codec returns plaintext: encrypt these rows and never log them.

On reload, `VERIFIED_UNSPENT` becomes `UNVERIFIED`. `SPENT` and `UNKNOWN` are unchanged. Merkle
paths are not stored; recheck nullifiers and fetch current-root paths before spending. Follow the
[atomic scan contract](V2_RUNTIME_AND_SCAN.md#scan-and-storage) for a custom store.

Legacy rows report `STORAGE_MIGRATION_REQUIRED`; scope mismatches report `STORAGE_SCOPE_MISMATCH`.
Do not relabel V1 rows or cursors. Preserve unresolved reservations and submissions when
[migrating](WALLET_RECOVERY.md). The SDK does not convert funds between protocol versions.
