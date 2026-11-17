# Secure Memory and Secret Lifecycle Future Work

## Document Status

- Status: Future Work
- Target: the next breaking release of `clairveil-android`, or an equivalent security-focused release
- Scope: memory lifetime and storage boundaries for Clairveil secrets generated, derived, decrypted, or consumed by the SDK
- Implementation status: the full native/vault design below remains future work. Incremental JVM hardening now supplies owned `SecretBytes32`, explicit close/redaction, a public-only address model and a replaceable V2 recovery port; see [current boundaries](V2_RUNTIME_AND_SCAN.md#secret-lifecycle-and-migration).

The [bundled native proof verifier](NATIVE_PROOF_VERIFICATION.md) processes public VK/PI23/proof only.
It does not implement this document's private-key/witness kernel or encrypted vault.
- Purpose: use this document to track current SDK limitations and to fix the API, storage, and test contracts before starting the secure memory implementation.

## Background

The SDK began with Kotlin/JVM models to prioritize protocol compatibility and feature validation.
Key buffers now have owned/redacted lifecycle wrappers, but decrypted notes and private scalar
intermediates still use ordinary JVM objects, byte arrays, immutable numbers and strings.

That structure is simple for feature work, but it has important limits.

- Immutable `String` and `BigInteger` values cannot be overwritten after use.
- `ByteArray.copyOf()`, data class `copy()`, hex conversion, and JSON conversion can create extra copies.
- The JVM garbage collector decides when objects are actually reclaimed.
- Public models can keep references to secrets for longer than a single operation.
- Serializing a decrypted note can turn note plaintext into a hex `String`.
- Even if the original bytes live off-heap, private scalar arithmetic in Kotlin can still create intermediate values on the JVM heap.

Because of that, applying `ByteBuffer.allocateDirect()` to individual types is not enough to create a meaningful security boundary. The creation, arithmetic, usage, and disposal of secrets need to move into a single ownership boundary.

## Future Work Goals

1. Remove long-lived secrets from ordinary Kotlin public models.
2. Make normal secret disposal explicit through `close()`, not dependent on garbage collection.
3. Prevent root seeds and derived private keys from being exposed to SDK consumers as raw bytes.
4. Keep private scalar and note plaintext intermediates inside native-owned memory whenever possible.
5. Store notes through a host-provided encrypted-at-rest vault, not as plaintext.
6. Apply the same disposal rules on success, failure, coroutine cancellation, and authentication cancellation.
7. Keep byte-for-byte protocol compatibility with the existing Go/JS conformance fixtures.

## Non-Goals and Limits

This future work does not guarantee the following.

- Complete protection against a rooted attacker or an already compromised process
- Complete protection against native process dumps, debuggers, or side-channel attacks
- Deletion of every copy created internally by Android framework, Credential Manager, or the network stack
- Complete zeroization of UI text or user-entered `String` values
- Privacy for public or chain-published data such as ciphertexts, commitments, nullifiers, transaction hashes, or receipts

The security goal is not "prove the value was removed from every memory location." The goal is:

> Minimize the number and lifetime of cryptographic secret copies owned by the SDK, and deterministically overwrite and free native memory owned by the SDK.

## Threat Model

Primary risks to reduce:

- Long-lived secrets leaking through heap dumps, crash dumps, or excessive logging
- Secrets from completed privacy operations remaining reachable from SDK objects
- SDK consumers extracting root/spend/view/disclosure keys through public APIs
- Decrypted notes appearing as plaintext in note databases or backups
- Temporary plaintext or witness data surviving exceptions or coroutine cancellation

Out of initial scope:

- Malicious OS or kernel
- Physical memory attacks
- Full constant-time guarantees for native cryptography
- Server-side retention of data sent to a prover or backend

## Data Classification

### S0: Public Data

Regular immutable Kotlin models can continue to represent these values.

- chain id and asset id
- transparent and shielded public addresses
- public keys
- commitments and already-published nullifiers
- public Merkle root and path components
- proof bytes and public inputs
- encrypted notes and encrypted disclosures
- transaction calldata, transaction hashes, and receipts
- KYC and denylist allow/deny results

### S1: Privacy-Sensitive Metadata

These values cannot be fully zeroized because they cross UI and network boundaries, but their lifetime and storage should be limited.

- amount
- recipient address
- memo
- relationship between selected notes and wallet balance
- privacy operation progress state
- Passkey assertion JSON

Policy:

- Do not place these values in routes, `SavedStateHandle`, analytics, exception messages, or general logs.
- Do not retain them beyond the UI or operation scope.
- Drop Passkey assertion references after passing them to the verifier or signing adapter.

### S2: Cryptographic Secrets

These values should move behind the native secret boundary.

- root seed
- spend private key/scalar
- view private key/scalar
- disclosure private key/scalar
- private note plaintext and note randomness
- decrypted disclosure plaintext
- private witness inputs
- temporary key material for encryption and key derivation

### S3: Keys Owned by External Security Systems

- Passkey private key
- Android Keystore non-exportable key

These values must not enter Clairveil SDK memory. The SDK should exchange signing challenges and verifiable results only.

## Current Change Points

### Secret Model

- `RootSeed` now supports `close()` but deliberately permits an owned `toByteArray()` export.
- `PrivacyMaterial` owns closable/redacted `SecretBytes32` properties. Explicit byte/hex exports remain possible; a native opaque-handle design is still future work.
- `ShieldedAddress.depositEncryptionSeed` has been removed. Do not reintroduce secret state through public address models.
- JVM wrappers do not erase private `BigInteger`, String or runtime/provider copies.

### Private Arithmetic

- Key derivation and private scalar arithmetic currently use immutable `BigInteger`.
- Keeping the seed in a direct buffer does not help if private scalar intermediates are created on the JVM heap.
- A meaningful native boundary requires moving private scalar arithmetic into native code as well.

### Note Lifecycle

- `StoredNote` directly holds a decrypted `ClairveilNote`.
- `StoredNoteRecordCodec` serializes a V2 plaintext row containing note hex as a `String`; host encryption remains required.
- `InMemoryClairveilNoteStore` can keep decrypted note object graphs alive for a long time.

### Serialization and Transport

- Hex, JSON, and protobuf conversions can create extra copies.
- If a remote prover contract receives private inputs, client-side zeroization alone cannot control server-side data lifetime.

## Target Architecture

```text
Host application
  |- UI operation state (S1, short-lived)
  |- Passkey / 7702 signer (private key is non-exportable)
  `- encrypted note vault implementation
             |
             v
Clairveil public Kotlin API
  |- public account/address
  |- chain gateway
  |- opaque secret session
  `- public transaction/proof result
             | opaque handle only
             v
Clairveil native secret kernel
  |- root seed and derived keys
  |- private scalar arithmetic
  |- note decryption/encryption
  |- private witness construction
  `- secure zero + free
```

### Split Public Account and Secret Session

Split the existing `PrivacyMaterial` into public and private surfaces.

```kotlin
public data class ClairveilPublicAccount(
    val accountId: String,
    val shieldedAddress: ShieldedAddress,
    val rootFingerprint: Bytes32,
    val spendPublicKey: ShieldedPublicKey,
    val viewPublicKey: ShieldedPublicKey,
    val disclosurePublicKey: ShieldedPublicKey,
)

public interface ClairveilSecretSession : AutoCloseable {
    val publicAccount: ClairveilPublicAccount

    suspend fun scanAndOpen(
        encryptedNotes: List<EncryptedNote>,
    ): List<OpenedNoteRef>

    suspend fun prepareDeposit(
        request: DepositRequest,
    ): PreparedDeposit

    suspend fun prepareTransfer(
        request: TransferRequest,
    ): PreparedTransfer

    suspend fun prepareWithdraw(
        request: WithdrawRequest,
    ): PreparedWithdraw

    override fun close()
}
```

`OpenedNoteRef` is an opaque identifier for a note stored inside the session. It is not note plaintext.

```kotlin
@JvmInline
public value class OpenedNoteRef internal constructor(
    internal val value: Long,
)
```

The implementation should avoid exposing raw native pointers. Prefer a session-local handle table that can reject references from other sessions, use-after-close, and double-free cases.

### Secret Type Rules

S2 types should not provide:

- `toByteArray()`
- `toHex()`
- value-revealing `toString()`
- data class `copy()`
- value-based `hashCode()`
- serialization annotations
- Parcelable/Serializable support

Raw import, where unavoidable, should be restricted to a one-shot callback or native import API.

```kotlin
public fun interface SecretImporter {
    fun importInto(destination: SecretSink)
}
```

The SDK cannot wipe input buffers owned by the caller. API docs must state that the original owner is responsible for wiping their source material immediately. Prefer Android Keystore/Passkey-backed derivation providers or signer callbacks over raw seed imports whenever possible.

### Native Memory Ownership

Recommended:

- Native code allocates memory directly.
- Kotlin holds only opaque handles.
- Native operations consume values in the same owned memory boundary.
- `close()` overwrites secret buffers in a way the optimizer cannot remove, then frees them.
- `close()` is idempotent, or duplicate close is clearly detected.
- Every native entry point rejects closed or invalid handles.

Not recommended:

- Allocating `ByteBuffer.allocateDirect()` in Kotlin and passing it through multiple layers
- Returning direct buffers from public APIs
- Treating `Cleaner` execution as the normal release mechanism
- Converting native buffers back into `ByteArray` or `BigInteger` for arithmetic

`ByteBuffer.allocateDirect()` can still be used for limited JNI I/O buffers, but it should not be the main ownership model for secret sessions because allocation, release, aliasing, slicing, and duplication are harder to track.

### Close and Coroutine Cancellation

High-level operations should generally look like this.

```kotlin
secretSessionFactory.open(accountRef).use { session ->
    session.prepareTransfer(request)
}
```

Requirements:

- Dispose operation-local secrets before normal return.
- Dispose in `finally` on exceptions.
- Use the same disposal path for coroutine cancellation.
- Dispose native input buffers immediately even when network requests are cancelled.
- `Prepared*` results must not contain S2 data.
- `Cleaner` should only be a fallback to limit leaks when a consumer forgets `close()`.

## Note Storage Future Work

### Storage Model

`ClairveilNoteStore` should stop persisting decrypted `ClairveilNote` values directly.

```kotlin
public data class EncryptedStoredNote(
    val chainId: String,
    val accountId: String,
    val commitment: Bytes32,
    val encryptedPayload: ByteArray,
    val state: NoteSpendState,
    val source: NoteSource?,
    val encryptedMetadata: ByteArray?,
)
```

Values that reveal wallet ownership relationships, such as amount, asset, recipient, or randomness, should live inside `encryptedPayload` by default. Plaintext indexes for query optimization require separate approval after documenting the leak impact and necessity of each field.

### Host-Provided Vault

The SDK should not force Room or SQLCipher. It should expose the encryption boundary as an interface.

```kotlin
public interface ClairveilNoteVault {
    suspend fun commitScan(update: EncryptedScanCommit)
    suspend fun listCandidates(accountId: String): List<EncryptedStoredNote>
    suspend fun updateSpendStates(updates: List<SpendStateUpdate>)
    suspend fun rollbackTo(heightOrBlock: Long)
}
```

Production implementation requirements:

- Use an Android Keystore non-exportable key or equivalent protection.
- Do not write plaintext notes to the database, journal, or backup.
- Keep note, cursor, and spend-state commits atomic.
- Define key invalidation and recovery policy.
- Partition storage per account or wallet.
- During migration, encrypt legacy plaintext records immediately after reading and remove plaintext where possible.

Passkey assertions are not stable encryption keys. Do not derive note vault keys directly from assertion bytes. If every execution must require user authentication, evaluate an Android Keystore key with per-use user authentication. This can conflict with background scan, so the product requirement must be decided separately.

## Passkey and EIP-7702 Boundary

The Clairveil SDK must not own Passkey private keys or 7702 signing keys.

```kotlin
public fun interface ClairveilAuthorizer {
    suspend fun authorize(request: AuthorizationRequest): AuthorizationResult
}
```

Policy:

- `AuthorizationRequest` should contain only domain, chain id, account, operation digest, and expiry.
- The host performs Passkey authentication and 7702 signing/delegation.
- Treat assertion JSON as S1 and forbid logging or persistent storage.
- The SDK should hold verified signatures/results, not raw assertion payloads, and only for a short time.
- Retries create a new authorization request instead of reusing the previous result.

## Native Implementation and Distribution Impact

Introducing a native kernel adds these release contracts.

- Supported ABIs: at least `arm64-v8a`; `x86_64` depending on emulator and test policy
- Explicit policy for `armeabi-v7a`, if needed
- Pinned CMake/NDK toolchain version
- Stripped symbols and separate native symbol archives
- JNI method registration strategy and targeted R8 consumer rules
- Native crash symbolication process
- AAR size validation per ABI
- Sanitizer builds and device/instrumentation tests

The native kernel language is undecided.

- C/C++: easiest direct Android NDK integration, but memory safety review is important.
- Rust: stronger memory safety properties, with additional Android toolchain and artifact management.
- Existing Go implementation: conformance benefits, but gomobile/FFI and binary size must be evaluated.

Regardless of language, the public Kotlin API must not depend on native implementation details.

## Error and Logging Policy

- Do not include secret values in exception messages.
- Allow `Bytes32.toString()` only for S0 types.
- S2 handle `toString()` should expose only type name and lifecycle state.
- Release logs should not include amount, address, or note selection by default.
- Convert native errors into stable error codes instead of exposing raw native messages.
- Do not put request JSON, pre-calldata source data, or assertions into crash report breadcrumbs.

## Future API Transition

### Removal or Breaking Change Targets

- `RootSeed.toByteArray()`
- `Bytes32` for secret values
- root/spend/view/disclosure key properties on `PrivacyMaterial`
- `ShieldedAddress.depositEncryptionSeed`
- `StoredNote.note`
- `StoredNoteRecordCodec.encode(...): String`
- scan APIs that return long-lived note plaintext to consumers

### Public Types That Can Stay

- `Bytes32`, after documenting it as S0-only for commitments, nullifiers, and public inputs
- `ShieldedAddress`, after restricting it to public address and public keys
- `EncryptedNote`
- chain gateway and public query models
- proof, public input, and transaction result models

### Legacy Compatibility Policy

A breaking release before production is recommended.

- Do not leave deprecated legacy secret APIs in the release artifact.
- Provide a migration guide and compile-time errors.
- If needed, allow legacy decode only in a separate one-shot migration tool.
- Do not let a legacy bridge extract raw keys from the new secret session.

## Work Phases

### Phase 0: Classification and Contract Freeze

- Classify every public API field as S0-S3.
- Write sensitive data-flow diagrams for each operation.
- Convert dump/log/storage bans into testable rules.
- Freeze Go/JS fixture outputs as the baseline.

Done when:

- Every S2 value has documented constructors, copy points, consumers, and disposal points.
- There are no unclassified public fields.

### Phase 1: Kotlin API Boundary Cleanup

- Introduce `ClairveilPublicAccount` and `ClairveilSecretSession`.
- Remove `PrivacyMaterial` and raw key export paths.
- Remove deposit encryption seed from `ShieldedAddress`.
- Apply an `AutoCloseable` lifecycle to S2 types.
- Best-effort wipe temporary Kotlin arrays in `finally`.

Done when:

- Ordinary SDK consumers cannot extract root/spend/view/disclosure raw bytes through public APIs.
- Unit tests cover close/cancel/error lifecycle behavior.

### Phase 2: Encrypted Note Vault

- Replace `StoredNote` with an encrypted storage model.
- Provide a host vault contract and sample Keystore-backed adapter.
- Remove the plaintext serializer.
- Define legacy note migration and key invalidation policy.

Done when:

- Production storage interfaces do not create plaintext note `String` values.
- Database/backup inspection tests do not find plaintext note canaries.

### Phase 3: Native Secret Kernel

- Move root/key derivation and private scalar arithmetic into native code.
- Move note encryption/decryption and witness private input handling into native code.
- Implement opaque session/note handle tables.
- Implement deterministic zeroization/free.

Done when:

- Private scalar arithmetic no longer uses JVM `BigInteger`.
- Native session handles are rejected after close.
- Sanitizer and stress tests pass.

### Phase 4: Integration and Verification

- Migrate Cosmos/EVM clients to the new session API.
- Connect the Passkey/7702 authorizer adapter contract.
- Revalidate Deposit/Transfer/Withdraw/Disclosure conformance.
- Validate release AAR ABI, size, R8, and crash symbolication.

Done when:

- Existing conformance fixtures still match byte-for-byte.
- Every state-changing operation requires a fresh authorization result.
- The release build contains no legacy raw secret APIs.

## Test Strategy

### API Guard Test

- Use reflection/API dumps to verify that forbidden raw export methods do not exist.
- Verify S2 types do not support serialization or Parcelable.
- Verify secret `toString()` does not include real values.

### Lifecycle Test

- Verify session close after success, exception, timeout, coroutine cancellation, and authentication cancellation.
- Reject double-close, stale handle use, and cross-session handle use.
- Stress-test repeated native allocation and disposal.

### Memory-Oriented Test

These tests are regression detectors, not proof that no copy exists anywhere.

- Run operations with known canary secrets.
- Use debug hooks to verify native-owned regions are overwritten after close.
- Check heap dumps for long-lived secret models or plaintext serializers.
- Use sanitizers to detect native heap leaks and use-after-free.

Debug hooks must be removed from release artifacts, and build-time checks should enforce that.

### Storage Test

- Search DB, WAL/journal, and backups for plaintext note canaries.
- Preserve atomic scan commit and rollback behavior.
- Fail closed when Keystore keys are invalidated.
- Stop legacy migration safely without deleting source data if migration fails.

### Conformance Test

- root derivation result
- spend/view/disclosure public keys
- shielded address
- note encryption/decryption
- commitment/nullifier
- transfer/withdraw payload hash
- disclosure encode/decode
- prover request/public input

Native and non-native implementations must match the existing fixtures.

## Completion Criteria

The secure memory future work is complete only when all conditions below are true.

1. SDK public APIs do not expose raw S2 keys.
2. Private scalars and private witnesses are not created as JVM `BigInteger`.
3. Secret sessions close deterministically on success, error, and cancellation.
4. Native S2 memory owned by the SDK is overwritten and freed on close.
5. Plaintext note hex/JSON persistent serialization is removed.
6. The production note vault provides encrypted-at-rest and fail-closed behavior.
7. Passkey private keys never enter the SDK.
8. Cosmos/EVM conformance fixtures still match.
9. ABI-specific release AAR, R8, and native symbolication validation pass.
10. Security limits and host application responsibilities are documented publicly.

## Key Risks and Responses

### Large Breaking Change

Response:

- Apply before production release.
- Provide an API migration guide.
- Prefer a separate migration utility over legacy compatibility APIs.

### Native Binary Size and Operational Complexity

Response:

- Explicitly limit supported ABIs.
- Restrict the native kernel to S2 operations.
- Validate artifact size budgets and symbol archives in CI.

### Incorrect Expectation of "Complete Deletion"

Response:

- Document the difference between best-effort wiping and deterministic owned-memory wiping.
- Include S0-S3 classification in public security documentation.
- State clearly that UI `String`, framework copies, and process compromise are out of scope.

### Conflict Between Background Scan and Per-Use Authentication

Response:

- Public event scan and encrypted payload collection may remain unauthenticated.
- Provide a profile that requires authentication when opening note plaintext, calculating balance, or preparing spending.
- Decide view-only key access policy from product requirements.

## Decisions Required Before Starting

1. Whether to allow an immediate breaking API release
2. Native kernel language and whether to reuse existing Go code
3. Whether `viewKey` should require per-use authentication or have a separate background-scan policy
4. Scope of private inputs sent to the remote prover and server-side retention policy
5. Whether the SDK provides a default production note vault adapter or only the host contract
6. Supported ABIs and minimum Android API level
7. Responsibility for migrating existing plaintext note storage

## Recommended Direction

- Ship this as a breaking release while the SDK is still pre-production.
- Clean up the Kotlin API boundary and encrypted vault before introducing the native kernel.
- Include private scalar arithmetic in the native kernel.
- Keep Passkey/7702 in the host signer; Clairveil should provide operation digests only.
- Decide `viewKey` authentication policy after confirming background privacy balance requirements.
