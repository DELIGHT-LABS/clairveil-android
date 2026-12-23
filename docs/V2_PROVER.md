# How the wallet proves and verifies

[한국어](V2_PROVER_KR.md) · [Wallet guide](WALLET_API.md)

The wallet fixes the transaction's public effects before proving. The **witness** contains the private inputs needed to prove those effects are valid. It stays in the app's process with on-device proving. If you use a remote prover, get the user's consent to send those inputs to that trusted prover before preparing. In either case the phone checks the proof with the [bundled verifier](NATIVE_PROOF_VERIFICATION.md) and an independently pinned verification key. Approve the chain signature separately, after verification.

## Protocol

Remote proving uses `POST /v2/prover/audit-field`, with JSON `version: "v1"` and circuit set `privacy-note-v1-u128-audit-field-v1`. On-device proving uses the same circuit set and binary witness without HTTP or JSON transport.

| Operation | Circuit ID | Secret gnark fields |
| --- | --- | ---: |
| Deposit | `deposit-audit-field-u128-v1` | 8 |
| Withdraw | `spend-audit-field-u128-v1` | 75 |
| Transfer | `joinsplit-2x2-audit-field-u128-v1` | 167 |
| Batch transfer | `batch-joinsplit-16x32-audit-field-u128-v1` | 1418 |

The binary witness starts with three big-endian uint32 counts: public fields, secret fields and total fields. Then come 23 public fields and the secret fields in circuit order, each a canonical 32-byte BN254 Fr element. The SDK rejects wrong counts, lengths, trailing bytes and out-of-range elements without reducing them. The public fields must match the wallet's PI23 exactly; the first two secret fields must match the preparation's audit encryption scalar and nonce.

The request has exactly `version`, `circuit_set_id`, `circuit_id`, `artifact_hash`, `public_inputs` and `witness`. Binary values use canonical base64, not hex. The response repeats the binding fields and replaces `witness` with a canonical 164-byte Groth16 `proof`. The SDK rejects duplicate or unknown keys, trailing JSON, excessive nesting, noncanonical values and mismatched echoes. Correct framing does not establish proof validity.

## Public inputs and owner signature

`AuditProofIntent` fixes the nullifiers, Merkle root, exact output effects, expiry and any public amount, asset and principal. Build outputs once; use the same effects for preparation and the witness. The deposit principal is the canonical creator address; the withdrawal principal is the canonical recipient address. Chain adapters must enforce those bindings, not substitute a relayer, fee payer or separate funder.

`AuditPublicInputs.context` builds PI0–20 locally: network and key ID limbs, epoch, audit key, expiry, Merkle root and counts, nullifier, commitment and disclosure roots, public amount, asset and target digest, and Aux. Single-operation and 2×2 vectors use their exact capacities; batch vectors are padded to 16 inputs and 32 outputs. `AuditPublicInputs.finalize` adds the two cipher-root fields (PI21–22) to make PI23. The wallet never relies on public inputs supplied by the prover.

For withdrawal, transfer and batch transfer, `AuditOwnerSigner` signs the `clairveil.audit.field.owner.v1` intent over the audit transcript, including the actual nonce and cipher roots. This is the privacy EdDSA signature, not the EVM or Cosmos transaction signature. Deposit does not require it. The host app manages key custody and approvals.

`JvmAuditWitnessBuilder` is for development. It reuses the selected notes, paths, outputs and disclosure blindings and checks the note, asset, amount and root bindings. Paths are exactly 32 levels deep; directions must match the leaf index. Inactive batch slots use zero and owner-key padding. JVM numbers cannot be reliably erased, and client prechecks do not cover every circuit constraint. Supply a reviewed `AuditWitnessProvider` outside local development. Use `GnarkAuditWitness.fromEncoded` to validate and copy a complete binary witness, not as a persistence format.

## Artifacts and readiness

`AuditVerifierArtifacts.load` still requires all four verification keys. `AuditVerifierArtifacts.loadSelected` takes the same original manifest and independently authenticated circuit identity, but enables exactly the non-empty set of circuits whose local verification keys you supply. It still checks all 12 ordered descriptors, all four PI23 schema and VK pins, and the bytes of each supplied VK. The artifact hash is SHA-256 of the exact complete manifest bytes, not reformatted JSON. Wallet verification does not load R1CS or proving keys.

The v0.6.1 audit-field set is development-only. It requires both the manifest's `development_only` marker and explicit `allowDevelopmentArtifacts = true`. Removing the marker does not make the bundle production-ready. Neither this check nor a valid proof establishes trusted-setup integrity.

The v0.6.1 consensus `circuit_config` identifies the circuits and reports `manifest_available=false`; that does not block a separately verified local bundle. The wallet still honors the halt flag. Before posting a witness, `HttpAuditFieldProver` checks that `/readyz` reports `ready` and advertises the V2 route. Readiness does not authenticate the prover's artifacts or replace local proof verification.

## On-device proving

For a batch-only integration, supply just the batch VK while keeping the full manifest and chain identity. The app must also pin the complete manifest hash from a trusted source: the chain identity does not authenticate the R1CS or proving-key digests.

```kotlin
val batch = AuditFieldCircuit.BATCH_TRANSFER
val artifacts = AuditVerifierArtifacts.loadSelected(
    manifestBytes, trustedCircuitIdentity, mapOf(batch to batchVerifyingKey),
    allowDevelopmentArtifacts = true
)
val local = OnDeviceAuditFieldProver(artifacts, trustedManifestHash) { circuit ->
    appPrivateProvingFiles(circuit) // AuditProvingFiles(r1csFile, provingKeyFile), or null
}
val proving = ClairveilProving(local, artifacts, reviewedCryptography)
```

The SDK does not bundle or download proving files. The host supplies immutable, app-private files on demand for the requested circuit. The native engine checks the R1CS and proving-key SHA-256 digests before decoding and caching them. `local.isAvailable(circuit)` checks the selection and native library, not file presence or integrity. A disabled circuit fails before building a witness or reserving notes. If files or the native engine are unavailable, the operation fails; there is no remote fallback or circuit substitution.

For a gnark `WriteRawTo` key, pass `rawProvingKeyHashes = mapOf(circuit to trustedRawSha256)` before the file provider and return the raw file for that circuit. The SDK checks the raw file against this independent pin and its canonical encoding against the manifest. Other circuits still use compressed keys.

If the next operation is known and its files are already local, `local.warmUp(circuit)` can move those checks and decoding ahead of the user's wait. It uses the same one-circuit cache as proving, with no witness, signing, note reservation, or network request. `true` means the pinned pair was cached; `false` means the worker was busy or the pair could not be loaded. Concurrent hints for the exact same pair share the pending load. New hints are skipped during a proof attempt or cache trim. Limit warm-up to the likely next circuit: a native decode that has already started cannot be interrupted, so it may delay a different operation.

Proving runs off the main thread, one native attempt at a time. Cancellation discards an in-flight result; a native call already running may finish before its worker is released. `local.clearCache()` waits for the worker and releases the process-wide in-memory cache without deleting the host's files.

Deposit, withdraw and transfer can run in a 32-bit process; 16×32 batch transfer requires 64 bits. `isAvailable` does not check free memory. Run the [device benchmark](../tools/test-on-device-prover.sh) on your lowest-memory target; use `CLAIRVEIL_PROOF_ABI=armeabi-v7a` to test 32-bit ARM on a dual-ABI phone.

## Lifecycle and integration

For this low-level example, the host supplies the trusted origin, runtime source, reviewed encryption and witness providers. Run it only after the user consents to sending private inputs to that origin.

```kotlin
val artifacts = AuditVerifierArtifacts.load(
    manifestBytes, trustedCircuitIdentity, localVerifyingKeys,
    allowDevelopmentArtifacts = true
)
val snapshots = AuditProofSnapshotSource { artifacts.snapshot(runtimeSource.load()) }
val session = AuditFieldProofSession(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    witnesses = reviewedWitnessProvider,
    snapshots = snapshots,
    artifacts = artifacts
)
val prepared = AuditPlaintext.fromNotes(kind, inputNotes, outputNotes).use { plaintext ->
    AuditProofPreparation.prepare(snapshots.load(), intent, plaintext, reviewedAuditEncryption)
}
val verified = session.prove(prepared)
verified.requireFresh(snapshots.load()) // Call again immediately before chain submission.
```

The session verifies the proof with the pinned key and locally constructed public inputs before returning `VerifiedAuditProof`. Both low-level prover adapters only return `UnverifiedAuditProof`; use a session or the wallet API for verification and freshness.

The session rechecks freshness before building the witness, before proving, after the response and after verification. Network, audit key and epoch, manifest and circuit identity must still match; the height cannot go backward. Halt or expiry rejects the attempt. The optional trusted `beforeWitness` hook can reserve inputs before witness construction; freshness is rechecked afterward. Do not persist secrets in the hook.

An attempt owns and clears its preparation, request and full witness on success, failure or cancellation. A competing call cannot take ownership or clear it. Prepare again for a new proof; never reuse the old scalar or nonce.

A verified proof contains public effects and proof bytes, not a transaction signature or receipt.
Review and approve **one step at a time**. Before submitting, recheck freshness and have the chain
adapter encode those exact effects. On timeout, keep inputs reserved and reconcile the original
transaction hash. Do not sign or send again while the outcome is unknown. See
[safe submission and helper continuation](WALLET_REFRESH.md#submit-one-approved-step-at-a-time).

## Sensitive transport

Send the witness only to an explicitly trusted prover you control or trust to handle private data. A verifier cannot make an untrusted recipient safe. Use HTTPS except for exact loopback development (`localhost`, `127.0.0.1` or `::1`). Supply an origin without credentials, query, fragment or path override. There are no redirects, automatic retries or fallback endpoints. The default proof timeout is 120 seconds; blocking JavaNet I/O runs off the caller thread. Cancelling a request can still leave a blocking socket waiting until timeout.

Do not log or store witness data. The SDK uses a byte buffer for the request body and wipes it afterward. Custom transports must implement `postJsonBytes` without converting the body to a string or logging it; the default method fails rather than falling back to a string request. Server-provided error text is redacted, while status, code and retryability remain available. Exported copies, provider buffers, `BigInteger` values and JVM runtime copies cannot be reliably erased.
