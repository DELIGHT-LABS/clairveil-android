# Cosmos V2 Local E2E

## Scope

The opt-in JVM harness exercises the actual Android SDK wallet API against a local
`clairveild` and `clairveil-proverd`, both built from Clairveil v0.6.1 commit
`fad307abddd0daa1c880f2e423668f5c58a0e578`. Transactions use real proofs, the bundled JNI
verifier, SIGN_MODE_DIRECT signatures, REST broadcast, committed receipts and typed scans.
This is not an Android screen or physical-device test.

Only disposable localnet identities, loopback HTTP and explicitly development-only
cryptography/artifacts are accepted. No existing wallet or remote testnet is used.
The script does not change the upstream checkout or download/reuse remote trust pins.

## Run

Install the SDK build toolchain, a Go version compatible with the pinned upstream,
Node.js 18 or newer, `git`, `jq`, `curl` and `lsof`. The default upstream checkout is a sibling named
`clairveil`; set `CLAIRVEIL_UPSTREAM` to use a different path containing the tag.

In a dedicated terminal:

```sh
bash tools/cosmos-v2-e2e.sh serve
```

The script extracts the pinned source under the ignored E2E build directory, builds
both binaries, prepares a fresh V4 genesis and funds disposable Alice/Bob/relayer
accounts. Withdrawal recipients are new unfunded addresses for each test run.

If no artifact directory exists, it builds/runs `clairveil-setup --development`;
this may take several minutes. If an existing artifact bundle is supplied, all twelve
checksums are verified before initial network configuration is generated. An existing
real-proof fixture bundle without its manifest can recover that exact manifest from the
fixture. An incomplete/mismatched bundle fails; it is not silently regenerated.
Never regenerate artifacts underneath an existing node genesis.

In another terminal:

```sh
bash tools/cosmos-v2-e2e.sh test
```

Stop only the processes recorded by this harness:

```sh
bash tools/cosmos-v2-e2e.sh stop
```

`up` backgrounds the services in an ordinary shell; `serve` keeps them attached to the
terminal and stops them on exit. `up` does not create an OS service or reboot persistence.

Ordinary unit tests exclude the E2E package. The live task is explicitly opted in and
always executes rather than accepting a cached success. There is no mock-Prover fallback.

## Configuration

| Variable | Default |
| --- | --- |
| `CLAIRVEIL_E2E_DIR` | `clairveil/build/e2e-v061` |
| `CLAIRVEIL_E2E_ARTIFACTS` | `clairveil/build/real-proof-artifacts-v061` |
| `CLAIRVEIL_E2E_RPC_PORT` | `28657` |
| `CLAIRVEIL_E2E_REST_PORT` | `29317` |
| `CLAIRVEIL_E2E_PROVER_PORT` | `28080` |
| `CLAIRVEIL_E2E_GRPC_PORT` | `29090` |
| `CLAIRVEIL_E2E_P2P_PORT` | `28656` |

Keep state and artifacts in the ignored `.clairveil-private/` or `clairveil/build/` directories, or in a private location outside the SDK checkout.
Use the same variables for `serve`, `test` and `stop`. Occupied ports cause an error;
the harness never stops another service. These ports and local fee/gas choices belong
to the test host, not SDK network defaults. Generated `endpoints.json` contains the
actual origins; `audit-config.json` pins nonce, initial height and circuit identity
independently of node responses. Local private keys remain in owner-only ignored files.
Do not attach these files, validator keys or full witnesses to bug reports.

## Assertions

- Deposit debits principal plus the configured fee; only scanning creates shielded notes.
- A real zero-amount deposit supplies the 2x2 helper note.
- Transfer credits another wallet and marks every consumed input spent from chain evidence.
- Batch produces two payments plus change in one proof/transaction, including public and
  recipient-encrypted Disclosure. On-chain payloads decrypt and match commitments/digests.
- A capacity run splits one note into sixteen, then spends all sixteen into thirty-two active
  outputs in one real batch transaction. A thirty-two-payment request needing change fails before proving.
- Direct withdrawal creates an exact note with separately approved user-paid helpers.
- Relay withdrawal preserves the recipient, charges only the relayer for the final transaction,
  and succeeds when that recipient has zero transparent balance. Notes never move to the relayer.
- Consolidation requires a user-paid merge before the final transfer.
- Spent proof replay is rejected before a relayer signs again; prepared handles are one-shot.
- A new reader resumes single-output pages using persisted partial-event checkpoints.
- Version-3 row reload demotes cached unspent status, preserves spent notes and resumes the
  paired checkpoint. Fresh nullifier queries restore the correct balance without replaying genesis.
- Approval past proof expiry does not broadcast or debit a fee, and releases local spend eligibility.
- Injected loss of acknowledgement after actual successful execution leaves an Unknown reservation;
  later scan reconciles it to ConfirmedSpent without retrying the transaction.
- Module reserve accounting equals total deposits minus withdrawals and preserves its invariant.

`runs/<id>/transactions.json` records public hashes, heights and actual gas for the main
flow. Fsynced submission journals record attempts/acceptance without full witnesses or
note plaintext. JUnit reports are under `clairveil/build/reports/tests/cosmosV2LiveE2e/testDebugUnitTest`;
XML results are under `clairveil/build/test-results/cosmosV2LiveE2e/testDebugUnitTest`.
Fresh privacy identities and balance deltas allow repeated runs on the same chain.

## Root Heights

`CommitmentPathsAtRoot.snapshot_height` is the root creation height, not the query block
height. Empty blocks and withdrawals can advance the chain while the root remains unchanged.
The SDK reads the tree at a pinned block, requests that exact root with `snapshotHeight = 0`
and `stateHeight = pinnedBlock`, then checks root, leaf count, metadata bounds and paths.
Custom query adapters must preserve that distinction and honor the block-height header.

## Limits

The reference note/reservation stores are in-memory. Row/checkpoint reconstruction and a
durable public journal are exercised, not Room/SQLCipher, cross-process database transactions
or actual Android process death. The 16/32 test is correctness evidence, not a throughput benchmark.
Relay uses a separate local signer to submit a verified handoff object, not an authenticated
network relay protocol/server. Production setup approval, native secret-memory hardening,
EVM deployment integration and physical-device/minified-runtime testing remain separate.
