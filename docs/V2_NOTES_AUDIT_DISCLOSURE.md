# V2 Notes, Audit And Disclosure

## Status And Boundaries

The chain-neutral `core.note.v2`, `core.disclosure.v2`, `core.audit.v2` and `core.transaction.v2` packages implement the fixed payload and audit Suite 2
contracts of Clairveil `v0.6.1`, peeled commit `fad307abddd0daa1c880f2e423668f5c58a0e578`.
It does not depend on Cosmos, EVM, a node URL, a prover URL or a database engine.
The single AAR is unchanged; future chain artifacts can depend on these shared primitives.

V2 is the only live SDK path. The [wallet API](WALLET_API.md) assembles these primitives, the
[V2 prover](V2_PROVER.md), [native verifier](NATIVE_PROOF_VERIFICATION.md) and shared
[transaction lifecycle](V2_TRANSACTIONS.md). Old note/Disclosure codecs and writers are removed.
An actual deployment-specific EVM V2 ABI and live-node E2E remain integration work.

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
validated nonidentity prime-subgroup keys, strict UTF-8 memos of at most 128 bytes and zero padding.
Decoders reject old domains, versions, reserved bits, trailing bytes, invalid points and noncanonical
fields. They do not guess a V1 or JSON fallback; the old runtime path is removed.

`V2NoteCipher.recover` additionally checks owner, expected commitment and the output-index-bound
transfer view tag. A successfully decrypted note alone is not chain inclusion or unspent evidence.
The host must validate scan provenance and refresh nullifiers before spending.

## Output Preparation And Disclosure

`V2OutputBuilder` prepares one public `V2OutputEffect` and separate private disclosure blindings.
The effect contains only recovery ciphertext, view tag, user disclosure metadata and self-view data.
Keep the preparation in trusted wallet memory; persist or transmit only its public effect when
appropriate. Export private blindings only to an approved trusted prover and close the preparation.

Deposit and the transfer change output omit **all** user/self disclosure fields. Change must return
to the owner. Transfer recipient and batch outputs carry a full-disclosure digest; their encrypted
self-view payload is optional. All-private user disclosure has no target, digest or payload.
Policies 1..7 select amount, recipient and sender fields with bits 1, 2 and 4. Undisclosed fields are
exact zero sentinels. Asset identity is always present. Public and recipient-encrypted modes share
the same selected plaintext. Full plaintext uses policy `0xffffffff` and bitmap 7.

Transfer and batch have different consensus digest domains and field orders. Pass `AuditKind`
explicitly for batch preparation/verification; a matching plaintext is not a matching digest.
`V2DisclosureService` verifies plane, digest, commitment and output index after decoding/decryption.
Decryption does not verify a transaction proof, chain inclusion or the source's authenticity.

`V2OutputEffects.encodeAux`/`auxDigest` implement the canonical Aux frame, including length prefixes
and zero digest sentinels. Commitments, proof, audit envelope, creator and fee payer are excluded
from Aux. The V2 PI23/proof path binds commitments and audit ciphertext roots; the Cosmos adapter
also enforces the deposit creator principal. A fee payer is not a replacement principal and is not
implicitly included in the proof. Withdraw recipient, not its relayer/creator, is proof-bound.

## Mandatory Audit Suite 2

Mandatory audit is **not** the historical per-output ECIES audit disclosure. It is a transaction-wide
Suite 2 field cipher whose ciphertext root is part of the proof's public inputs.

- `AuditKeyV2` validates a 64-byte public point and its suite-bound key ID.
- `AuditContextV2` validates PI0..20, widths, kind/counts and key identity. The network digest binds
  chain ID, genesis nonce and circuit set `privacy-note-v1-u128-audit-field-v1`.
- `AuditPlaintext.fromNotes` derives the exact layouts from selected notes: deposit has asset,
  amount and recipient keys; withdraw has asset and **input commitment**, not withdraw amount;
  transfer has input commitments and output amounts/keys; batch pads 16 input and 32 output slots.
  It checks ownership, duplicates, conservation and uint128 totals where applicable.
- `AuditEnvelopeV2` validates version 2/suite 2 header, nonce, ephemeral point, canonical ciphertext
  fields and tag. Structural parsing is not authentication.
- `AuditEncryptionProvider` and `AuditDecryptionProvider` are trusted cryptographic runtime ports.
  A native provider can return an envelope through `parse` and an encryption through `fromProvider`.
  The provider owns secret scalar validation and cryptographic correctness; public-root validation
  is not proof verification or a substitute for a trusted provider.
- Encryption samples a fresh scalar and nonce for each attempt. Retrying/proving with changed
  context requires a new preparation. The same encryption cannot be rebound to another context.
- `AuditAuthorizationV2` carries key ID, positive uint64 epoch and public envelope. Its validation
  checks metadata/shape, not proof validity. Registry trust, activation/expiry and chain policy must
  come from validated runtime configuration before constructing the context.

`AuditFieldCipher.developmentJvm()` is explicitly **development/conformance-only**. Its Poseidon2,
SAFE schedule, encryption and decryption match the frozen Go vectors, but JVM `BigInteger` field
and curve arithmetic is variable-time. No client automatically selects it. Production audit needs
a reviewed constant-time native provider; this repository does not yet ship one. The reused JVM
ECIES/key derivation also does not claim the upstream native constant-time/secure-memory profile.
`close()` clears owned byte arrays, not immutable numbers, exported copies or all JVM memory.
No secret-memory or full `v0.6.1` production-readiness claim is made by this work.

## Storage Contract

Stored notes use only `AUDIT_V2`. The legacy serializer and independent cursor setters are removed.
A note has one canonical randomness field, no legacy rho/blinding aliases, and recipient keys are derived from
its shielded address. Notes redact their default string representation.

For V2 persistence use `StoredNoteRecordCodec`, **row version 3**. The row version is independent
of binary payload version 2 and reservation schema versions. Bind a dedicated partition first:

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

The host obtains `genesisNonce` from trusted network configuration, not an arbitrary remote response.
Every row binds chain, pool, shielded owner, network digest and payload version. Commitment,
optional nullifier, asset metadata and ownership are revalidated. Unknown fields and malformed rows
fail closed. Room/SQL encryption, key custody, transactions and cross-process locking remain host
responsibilities. The codec itself is plaintext and must not be logged or stored unencrypted.

After loading, cached `VERIFIED_UNSPENT` becomes `UNVERIFIED`; `SPENT` stays spent and `UNKNOWN`
stays unknown. Cached Merkle paths are not serialized. Refresh nullifiers and obtain current-root
paths before planning/proving. This does not require replaying genesis solely to refresh spent state.

`commitScan` must atomically persist notes, nullifier statuses, the complete cursor and validation
snapshot, with optimistic expected-cursor checks. A V2 commit must include its exact `scope`.
The in-memory reference store checks it before any mutation and rejects mixed-format writes.
A custom store must implement the same checks within its database transaction. A row codec alone
does not provide scan consistency, rollback handling or reservation lifecycle atomicity.

Never relabel V1 rows/cursors as V2, silently reinterpret an old row or drop unresolved reservations
and submission journals. Open a new namespace, retain unresolved evidence for reconciliation and
explicitly rescan/backfill from a trusted checkpoint when upgrading. Old rows report
`STORAGE_MIGRATION_REQUIRED`; network/owner mismatches report `STORAGE_SCOPE_MISMATCH`.
No automatic V1-to-V2 fund conversion or chain migration is provided.

## Reference Validation

`conformance/audit_v2/final_{deposit,spend,join,batch}.json` are unmodified upstream frozen KATs
from `x/privacy/crypto/auditfield/testdata` at the commit above. They cover exact envelope bytes,
cipher roots and decrypted fields. Test-only deterministic encryption uses scalar 101 and the
fixture nonce; this is not a public deterministic encryption API.

`privacy_fixed_v2_go_v0_6_1.json` is generated by the pinned Go implementation using
`tools/generate-v2-fixture.sh`. It covers amounts 123, `2^64` and `2^128-1`, exact note encodings,
commitments/nullifiers, all seven user policies and full disclosure, transfer/batch digests,
Go-encrypted recovery/disclosures and deposit Aux. Ciphertext generation is randomized; plaintext
and digest expectations are deterministic. Regeneration leaves the upstream checkout unchanged.

```sh
bash tools/generate-v2-fixture.sh /path/to/clairveil
```

Android tests additionally cover corruption, wrong keys/context/output index, all frame kinds,
sentinels, padding/UTF-8, ownership/change, batch padding/overflow, explicit secret lifetimes,
database reloads and atomic partition rejection. These are local unit/conformance checks, not a
node/prover E2E result, proof-success claim or side-channel certification.
