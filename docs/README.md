# Documentation

[한국어](README_KR.md) · [SDK home](../README.md)

Building a wallet? Start with [Wallet integration](WALLET_API.md). The pages below are for the next question you need to answer, not required reading in order.

| Task | Guide |
| --- | --- |
| Install the SDK in another app; package or shrink an AAR | [Distribution and R8](DISTRIBUTION_AND_R8.md) |
| Connect an account, show a balance, approve a transfer or withdrawal | [Wallet integration](WALLET_API.md) |
| Save notes, avoid double-spending, recover after restart or migrate old data | [Storage and recovery](WALLET_RECOVERY.md) |
| Connect an existing chain signer | [Cosmos](COSMOS_SDK_ADAPTER.md) · [EVM](EVM_PRECOMPILE.md) |
| Try the flows and understand the test results | [Sample app](../app/README.md) · [Local Cosmos E2E](COSMOS_V2_LOCAL_E2E.md) · [Validation](VALIDATION_SUMMARY.md) |

### Protocol reference

| Question | Reference |
| --- | --- |
| How are amounts encoded, and how are inputs and change bound to a transaction? | [Amounts](AMOUNTS.md) · [Transactions](V2_TRANSACTIONS.md) |
| How does the SDK discover notes and check whether they were spent? | [Runtime and scan](V2_RUNTIME_AND_SCAN.md) |
| What is encrypted and who can read it? | [Notes, audit and Disclosure](V2_NOTES_AUDIT_DISCLOSURE.md) |
| What does the prover receive, and what does the phone verify? | [Prover protocol](V2_PROVER.md) · [Native proof verification](NATIVE_PROOF_VERIFICATION.md) |

### Maintaining the SDK

[Architecture](ARCHITECTURE.md) explains ownership, [package layout](PACKAGE_LAYOUT.md) locates the code, and [module boundaries](MODULE_DESIGN.md) describes possible future extraction. [Secure memory](SECURE_MEMORY_FUTURE_WORK.md) is planned work, not a shipped backend. The [v0.4.0 work split, Korean](REMAINING_WORK_SPLIT_KR.md) is historical, not an integration guide.
