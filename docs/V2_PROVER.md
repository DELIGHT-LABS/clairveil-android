# V2 Audit-Field Proof Preparation And Prover

## Scope And Status

Reference: Clairveil `v0.6.1`, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`.
`core.proof.v2` constructs the public proof contract. `prover.v2` owns witness serialization,
artifact validation, trusted-prover transport and the mandatory local-verifier boundary.
Neither depends on Cosmos/EVM, a database, wallet UI or a particular network endpoint.

The default [wallet API](WALLET_API.md) assembles these layers. V1 clients, prover routes and codecs are removed.
All four circuits, PI23/owner intent, full witness framing, trusted V2 HTTP, exact binding and pinned artifacts
are implemented. The [bundled Groth16 verifier](NATIVE_PROOF_VERIFICATION.md) is mandatory in the wallet path.
The lower-level proof session retains an advanced verifier port; do not inject a test stub in a wallet.

[Transactions](V2_TRANSACTIONS.md) share selection/reservation/proving and explicit one-transaction approvals.
Cosmos V2 encoding and a downstream EVM V2 adapter port are available.
[Local Cosmos HTTP E2E](COSMOS_V2_LOCAL_E2E.md) exercises actual proving and chain execution.
A production native secret backend, actual deployment-specific EVM ABI and physical-device validation remain separate.

## Protocol

All operations use `POST /v2/prover/audit-field`; JSON request/response `version` remains `v1`.
The circuit set is `privacy-note-v1-u128-audit-field-v1`.

| Operation | Circuit ID | Secret gnark fields |
| --- | --- | ---: |
| Deposit | `deposit-audit-field-u128-v1` | 8 |
| Withdraw | `spend-audit-field-u128-v1` | 75 |
| Transfer | `joinsplit-2x2-audit-field-u128-v1` | 167 |
| Batch | `batch-joinsplit-16x32-audit-field-u128-v1` | 1418 |

Every witness has 23 public fields, then those secret fields in the tagged Go circuit schema order.
Its binary header is three uint32 BE counts: public, secret, vector length. Each vector entry is one
canonical 32-byte BN254 Fr value. Counts, size, trailing bytes and every field are checked without
reducing out-of-range values. The public part must match the locally constructed PI23 exactly;
the first two secret fields must match this preparation's encryption scalar and nonce.

The JSON request has exactly `version`, `circuit_set_id`, `circuit_id`, `artifact_hash`,
`public_inputs`, `witness`. All binary values are base64, not hex. The response replaces `witness`
with a canonical 164-byte Groth16 `proof`, repeating all other binding fields. Duplicate/unknown
keys, trailing JSON, excessive nesting, noncanonical base64/fields and mismatched echoes fail closed.
Canonical proof framing is not the Groth16 pairing check.

## Public Inputs And Owner Signature

`AuditProofIntent` contains immutable public effects: nullifiers, Merkle root, exact output effects,
expiry and transparent amount/asset/principal where applicable. It does not create another note or
encrypt a replacement output. Build outputs once and use the same effects for preparation and witness.
For deposit, principal is the canonical creator bytes; for withdraw, the canonical recipient bytes.
It is never a relayer, fee payer or funder override. Chain adapters must enforce the address binding.

`AuditPublicInputs.context` derives PI0..20 locally: network/key limbs, epoch, audit key, expiry,
root/counts, exact-capacity nullifier/commitment/disclosure roots, public amount/asset/target and Aux.
Single/2x2 vector capacity differs from batch's padded 16/32 vectors. Encryption then determines
the two cipher-root fields, yielding final PI23. No prover-provided public witness is trusted.

Withdraw/transfer/batch use the final `clairveil.audit.field.owner.v1` intent over the audit transcript,
actual nonce and cipher roots. `AuditOwnerSigner` produces the privacy EdDSA signature, **not** the
normal EVM/Cosmos transaction signature or a signature over the earlier legacy intent.
Deposit does not need that owner-intent signature. The host owns custody and approval UI.

`JvmAuditWitnessBuilder` reuses selected notes/paths, outputs and their disclosure blindings, checks
the note/asset/amount/root bindings and packs the four circuit layouts. Merkle depth is exactly 32;
directions must agree with the leaf index. Inactive batch slots follow Go's zero/owner-key padding.
It is explicitly a development backend: immutable private JVM numbers cannot be securely erased,
and not every circuit constraint is a client-side precheck. A failed relation must not become a proof.
Production hosts supply a reviewed `AuditWitnessProvider`; complete imported witnesses can also be
checked/copied using `GnarkAuditWitness.fromEncoded` without exposing a JSON persistence model.

## Artifacts And Readiness

`AuditVerifierArtifacts.load` takes exact local manifest bytes, independently authenticated circuit
identity and all four local verification keys. It validates the ordered 12 canonical descriptors,
VK SHA-256s, all four pinned public-input schema hashes and identity equality. The artifact namespace
hash is SHA-256 of the **exact manifest bytes**, not reformatted JSON or an operator's arbitrary label.
Wallet verification does not require loading large R1CS/proving keys; the prover validates those.

The tagged audit-field set is development-only. Both the `development_only` marker and explicit
`allowDevelopmentArtifacts = true` are required. Removing the marker cannot promote a development
bundle to production. This is not a trusted-setup integrity check or a production authorization.

Consensus `circuit_config` reports circuit identity, not local artifact inventory; in this tag it
returns `manifest_available=false`. That must not block a separately validated local artifact bundle.
Preparation/freshness checks use the halt flag; local artifacts and prover readiness are separate.
`HttpAuditFieldProver` checks `/readyz` for `ready`, the V2 route and `audit-field-v1` before posting.
Readiness alone does not prove remote artifacts match: mandatory local verification prevents that
assertion from substituting for proof validity.

## Lifecycle And Integration

```kotlin
val artifacts = AuditVerifierArtifacts.load(
    manifestBytes, trustedCircuitIdentity, localVerifyingKeys,
    allowDevelopmentArtifacts = true
)
val snapshots = AuditProofSnapshotSource { artifacts.snapshot(runtimeSource.load()) }
val prepared = AuditPlaintext.fromNotes(kind, inputNotes, outputNotes).use { plaintext ->
    AuditProofPreparation.prepare(snapshots.load(), intent, plaintext, reviewedAuditEncryption)
}
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = reviewedWitnessProvider,
    snapshots = snapshots,
    artifacts = artifacts
)
val verified = session.prove(prepared)
verified.requireFresh(snapshots.load()) // Also required immediately before later chain submission.
```

The verifier receives the selected circuit, checksum-validated VK bytes, SDK-constructed gnark public
witness and canonical proof bytes. The default `GnarkAuditProofVerifier` performs real local Groth16
verification; the port remains replaceable. There is no remote verification fallback or framing-only success path. `UnverifiedAuditProof` is
deliberately distinct from `VerifiedAuditProof`; the latter is issued only by the verified session.
Low-level request/HTTP APIs remain available to advanced callers, who must use `close()`/`use`,
own freshness/retry policy and never treat their unverified response as a verified result.

The session checks fresh namespace/expiry before witness construction, immediately before proving,
after the response and after local verification. Network, key/epoch, exact manifest and circuit
identity must still match; height may advance, not regress behind preparation. Halt or expiry rejects
the attempt. A competing attempt cannot clear the first caller's live secrets. Every owned attempt
clears preparation/request/full witness on success, failure or cancellation. Re-proving needs a fresh
preparation, not reuse of an old scalar/nonce. The optional trusted `beforeWitness` hook runs under
the claimed attempt; freshness is rechecked afterward. The shared V2 operation preparer uses it to
reserve all inputs before witness construction and manages reservation rollback separately.

Successful results contain public effects/proof only and are not a signature, broadcast or receipt.
Later chain adapters must recheck freshness and encode exactly these bound effects. They cannot use
the retained legacy encoders for this result. Byte-identical transaction retransmission/reconciliation
is a separate submission concern, not permission to retry proving with an old preparation.

## Sensitive Transport

The complete witness reveals transaction secrets. Use only an explicitly trusted local/controlled
prover. HTTPS is required except exact loopback development; URL credentials/query/fragment/path
overrides are rejected. There are no redirects, automatic retries or alternative prover endpoints.
Default proof timeout is 120 seconds; blocking JavaNet I/O runs off the caller thread. Cancellation
is cooperative; an already-blocking socket may wait until its timeout.

The sensitive body is encoded as owned bytes, never a witness-bearing JVM String, and wiped after
the request. Custom transports must implement `postJsonBytes` without a String conversion or logging;
the default interface fails rather than falling back to string transport. Arbitrary server error
messages are redacted because they may echo witness data. Status/code/retryability remain typed.
Exported witness copies, framework/provider buffers, BigInteger values and JIT/GC copies still cannot
be fully erased. No full secure-memory guarantee is made.

## Validation

`privacy_prover_v2_go_v0_6_1.json` is generated from the exact tag. It verifies PI23, owner intent,
schema hashes, secret-field order/count, gnark binary encoding and HTTP JSON against Go APIs.
Its proof is canonically framed **but not a valid audit proof**, and its VK bytes are checksum-only
test data. Test verifier stubs are explicitly test-only. The old shape-only mock is not reused as
valid semantic or proving evidence.

```sh
bash tools/generate-prover-v2-fixture.sh /path/to/clairveil
```

Normal-note witness tests also export synthetic test-only requests under `clairveil/build/v2-witness-checks`.
The same tagged helper can decode them into the real four Go circuit assignments and check their
constraint relations. This is a relation check, not trusted-setup/proving/pairing or node E2E:

```sh
bash tools/generate-prover-v2-fixture.sh /path/to/clairveil /absolute/path/to/clairveil-android/clairveil/build/v2-witness-checks
```

Neither helper modifies the upstream checkout. AAR consumers do not need Go or the NDK.
Building the SDK's native verifier requires Go/NDK, including for ordinary
local tests. See [native verification](NATIVE_PROOF_VERIFICATION.md) for actual proof fixtures,
toolchain requirements and remaining production secret-backend/deployment validation.

After replacing this frozen prover fixture, regenerate the dependent Cosmos wire vectors with
`tools/generate-cosmos-v2-fixture.sh`; they deliberately reuse its exact public effects/envelopes.
