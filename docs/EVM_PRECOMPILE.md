# EVM precompile integration

[한국어](EVM_PRECOMPILE_KR.md) · [Wallet integration](WALLET_API.md)

Use `ClairveilEvmClient(deployment, rpc, signer, abi, queries)`. A privacy precompile is a chain-provided contract at a specific address. Obtain its address, ABI and network identity from the deployment operator. An empty address, a working REST endpoint or a transaction hash does not establish support.

## What to supply

| Component | Contract |
| --- | --- |
| `deployment` and `abi` | Pin the EVM and privacy chain IDs, precompile address, native asset and ABI identity. The trusted `EvmV2AbiAdapter` encodes the exact effects of a `VerifiedAuditProof`, validates the simulation return, and checks the receipt’s deployment-specific event against those effects. Do not accept an ABI from a transaction request. |
| `rpc` and `signer` | Use the wallet’s chain-aware signer. It owns nonce and gas policy. The SDK checks both chain IDs and the sender, simulates the exact sender, destination, value and calldata, then requests a signature. |
| `queries` | Supply the common height-pinned privacy read API for audit configuration, note scans, nullifiers and paths. Reading notes does not require the precompile signer. |

## Value and confirmation

For a native deposit, `value` must equal the proof-bound amount, the asset must match the deployment, and the sender must be the funding account. All other privacy calls carry zero value. Preparing or merging notes is user-paid. Only the final withdrawal can be handed to a relayer; the recipient stays bound to the proof.

Record the expected Keccak-256 hash of the signed bytes and the node’s acceptance before polling. A successful receipt must match the sender and destination **and** pass the ABI’s event checks. Until then, do not credit a note or release reserved inputs.

### IPrivacy V2

For deployments matching `@maroo-chain/contracts@0.1.0/IPrivacy`, use the bundled adapter for deposit, transfer, batch transfer and withdrawal:

```kotlin
val abi = IPrivacyV2Abi(evmChainId, privacyChainId, precompileAddress, AssetId(nativeDenom))
val client = ClairveilEvmClient(abi.deployment, rpc, signer, abi, queries)
```

Before a direct submission, save `abi.expectedEvent(verifiedProof, payer)` in the authenticated journal. Use `abi.recoverDirectSubmission(signedHash, payer, expectedEvent, result, lookupReceipt)` during submission or after restart (`result = null`). It reads the original hash; it never rebroadcasts.

| Receipt outcome | What the wallet can conclude |
| --- | --- |
| `CONFIRMED` | The mined receipt matches the expected payer, deployment and privacy event. Scan to update notes. |
| `REVERTED` | The transaction failed on chain. For direct submissions, follow [input recovery](WALLET_RECOVERY.md#after-restart) before reusing notes. |
| `INCLUDED_UNVERIFIED` or no matching receipt | Do not display a confirmed payment or release inputs. Keep the journal for reconciliation. |

For sponsored withdrawals, persist `abi.withdrawalCallDigest(proof, payer)` before handoff. Use `abi.inspectRelayedWithdrawalReceipt` with the receipt and calldata retrieved from your node for the **same** returned hash. A relay response or a matching amount alone is not evidence. For history lookup, `abi.decodeHistoryHints(calldata)` extracts commitments and nullifiers without proving ownership, inclusion or spending. These helpers describe IPrivacy V2; other deployments can supply their own ABI adapter.

The [Maroo sample](../app/README.md#maroo-testnet) simulates a deposit without signing. [Transaction lifecycle](V2_TRANSACTIONS.md)
