# Package Layout

| Package | Responsibility |
| --- | --- |
| core.account / amount / asset / encoding / types | Identity, canonical keys/addresses, uint128 and shared encodings |
| core.note.v2 / disclosure.v2 / audit.v2 | Current note, user/self-view disclosure and audit encryption contracts |
| core.proof.v2 / transaction.v2 | Immutable intent, PI23, output effects and one-attempt preparations |
| core.scan / runtime / query / merkle / planning | Typed scan validation, authenticated runtime, reads, paths and pure selection |
| query.rest / runtime | REST adapters and trusted runtime assembly |
| storage | Scoped V2 atomic checkpoint store and version-3 row codec |
| reservation | Durable multi-input lifecycle and reconciliation |
| prover.v2 / prover.v2.gnark | Witness/prover protocol and actual bundled verification |
| operation.v2 | Chain-independent V2 reserved-spend lifecycle |
| wallet | App entry point, configuration and internal assembly helpers |
| cosmos.transaction.v2 | Cosmos V2 messages and submission |
| evm.transaction.v2 | Explicit downstream V2 ABI port and guarded EVM submission |

One named top-level type per production file is enforced.
Feature services do not depend back on facades. There is no second legacy privacy execution tree.
The Ethereum EIP-155 legacy transaction signer is a valid Ethereum transaction format, not a Clairveil V1 writer.

See [module boundaries](MODULE_DESIGN.md) and [wallet integration](WALLET_API.md).
