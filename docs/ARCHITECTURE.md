# SDK architecture

[한국어](ARCHITECTURE_KR.md) · [Wallet API](WALLET_API.md)

`ClairveilWalletReader` scans notes and reads balances without a signer or prover. `ClairveilWallet` also prepares and submits transactions. The app supplies the signer, encrypted storage, approval UI and network configuration.

| Package | Responsibility |
| --- | --- |
| `core` | Accounts, amounts, note formats and cryptography; no network or database access. |
| `query` · `storage` | Read chain state and persist recovered notes with their scan cursor. |
| `reservation` · `operation` | Reserve inputs, record submission attempts and reconcile their results. |
| `prover` | Build the witness and verify the proof locally. |
| `wallet` | Balance, planning and transaction APIs. |
| `cosmos` · `evm` | Chain-specific signing and submission. Neither adapter depends on the other; the EVM integration supplies the deployment ABI. |

The node supplies the chain view; the SDK is not a light client. The prover receives private inputs but cannot sign transactions. See [prover configuration](V2_PROVER.md) and [transaction recovery](WALLET_RECOVERY.md).
