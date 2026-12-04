# EVM precompile integration

[한국어](EVM_PRECOMPILE_KR.md) · [Wallet integration](WALLET_API.md)

Obtain the precompile address, ABI and network identity from the deployment operator. The AAR
does not bundle a chain-specific ABI. A successful call alone does not prove the precompile is deployed.

## What to supply

| Component | Contract |
| --- | --- |
| `deployment` and `abi` | Pin both chain IDs, the precompile address, native asset and ABI identity. A trusted `EvmV2AbiAdapter` encodes the exact `VerifiedAuditProof` effects and verifies simulation results and receipt events. Do not accept an ABI from a transaction request. |
| `rpc` and `signer` | The wallet signer owns nonce and gas policy. The SDK checks the chain IDs and sender, then simulates the exact sender, destination, value and calldata before asking for a signature. |
| `queries` | Supply [height-pinned privacy reads](V2_RUNTIME_AND_SCAN.md). Reading notes does not require the signer. |

```kotlin
val client = ClairveilEvmClient(deployment, rpc, signer, abi, queries)
```

## Value and confirmation

For a native deposit, `value` equals the proof-bound amount, the asset matches the deployment,
and the sender funds the deposit. All other privacy calls carry zero value.

Persist the Keccak-256 hash of the signed bytes before broadcast and the node’s acceptance before
polling. A successful receipt must match the sender and destination **and** pass the ABI’s event
checks. Until then, do not credit outputs or release reserved inputs.

### Receipt recovery

Use `RecoverableEvmV2AbiAdapter` to reconcile a direct or relayed transaction. Before direct
submission, save `abi.expectedEvent(verifiedProof, payer)` in the authenticated journal.
`abi.recoverDirectSubmission(signedHash, payer, expectedEvent, result, lookupReceipt)` looks up
the original hash without rebroadcasting. Pass `result = null` after restart.

| Receipt outcome | What the wallet can conclude |
| --- | --- |
| `CONFIRMED` | The mined receipt matches the expected payer, deployment and privacy event. Scan to update notes. |
| `REVERTED` | The transaction failed on chain. For direct submissions, follow [input recovery](WALLET_RECOVERY.md#after-restart) before reusing notes. |
| `INCLUDED_UNVERIFIED` or no matching receipt | Do not display a confirmed payment or release inputs. Keep the journal for reconciliation. |

Only the final withdrawal can be relayed. Before handoff, persist `abi.withdrawalCallDigest(proof, payer)`.
Use `abi.inspectRelayedWithdrawalReceipt` with receipt and calldata fetched for the **same** hash.
A relay response, matching amount or identifiers extracted from calldata do not prove inclusion.

The [Maroo sample](../app/README.md#maroo-testnet) simulates a deposit without signing. [Transaction lifecycle](V2_TRANSACTIONS.md)
