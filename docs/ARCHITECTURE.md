# How the wallet SDK fits together

[한국어](ARCHITECTURE_KR.md) · [Wallet guide](WALLET_API.md) · [Package map](PACKAGE_LAYOUT.md)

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

The SDK ships one AAR. Shared code cannot depend on either chain adapter, and Cosmos and EVM do not depend on one another. `verifySdkBoundaries` compiles these source sets independently. See [module boundaries](MODULE_DESIGN.md) for the dependency rules and [validation](VALIDATION_SUMMARY.md) for what has actually been tested.
