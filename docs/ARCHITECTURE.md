# How the wallet SDK fits together

[한국어](ARCHITECTURE_KR.md) · [Wallet guide](WALLET_API.md)

The wallet API has two paths. A reader observes the chain and updates the account's local notes. A spending wallet is also a reader, with the extra ability to prepare **one** transaction for approval.

| Owner | Responsibility |
| --- | --- |
| Host wallet | Unlock account material; choose the network, trusted prover and fees; keep keys, encrypted storage, journal and approval UI. Supply a relay service only when offering sponsorship. |
| Shared SDK | Check the network against pinned settings, discover notes, verify unspent evidence, reserve inputs, construct the intended effects and verify the returned proof locally. |
| Cosmos or EVM adapter | Turn the same verified effect into chain-specific bytes. Use the host signer, check acceptance and verify the committed result. EVM needs the ABI for the actual deployment. |
| Node and trusted prover | The node supplies the chain view. The prover receives private inputs and returns a proof; it does not hold transaction signing authority. |

## Reading is not spending

`ClairveilWalletReader.open(...).refreshBalance(asset)` needs unlocked privacy material and a note recovery backend, but no chain signer or prover. A scan commits notes and cursor together. Only explicit nullifier evidence establishes whether a note is unspent. The node is trusted for its chain view; this is not a light client.

## One approval per transaction

```text
prepare → verify proof → review → sign → record attempt → broadcast → confirm → scan
```

The prover sees private data **before** review, so the app obtains consent before preparation. The bundled native verifier receives only public inputs, proof and verification key. It does not replace the secret-handling backend. The supplied JVM secret implementation is for development only.

An approval covers the actual outputs of the step, including change. A zero note or merge is a separate user-paid transaction. A relayer can pay only for the final withdrawal. A timeout keeps the inputs reserved until journal and chain evidence agree; never retry by signing again. [Transaction lifecycle](V2_TRANSACTIONS.md) · [Recovery](WALLET_RECOVERY.md)

## Where to change the code

The SDK ships one AAR from `:clairveil`. Start in the package that owns the behavior:

| Package | Owns |
| --- | --- |
| `core` | Accounts, amounts, note and Disclosure formats, audit encryption and protocol rules. No network or database. |
| `query` · `storage` | Pinned chain reads and scans; the note store commits recovered notes and their cursor together. |
| `reservation` · `operation` | Reserve inputs, record submission and reconcile an uncertain result. |
| `prover` | Prepare a witness and verify the returned proof. The public-data verifier lives in `clairveil/native/auditverifier`. |
| `wallet` | Compose those services into the reader and the spending API. |
| `cosmos` · `evm` | Adapt chain-specific signing and submission to the same wallet contract. Neither depends on the other. |

Dependencies point inward: adapters use the wallet, the wallet uses shared services, and those services use core types. Run `./gradlew :clairveil:verifySdkBoundaries` to compile the shared code without either adapter and then each adapter independently. See [validation](VALIDATION_SUMMARY.md) for behavioral and device coverage.
