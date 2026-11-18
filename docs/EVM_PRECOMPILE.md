# EVM V2 Adapter

Clairveil defines the common V2 proof/effect contract, not a universally deployed EVM V2 ABI.
A precompile is chain-provided execution at an address; an ordinary empty address is not a privacy module.
Do not infer support from LCD availability or a successful transaction hash alone.

`ClairveilEvmClient(deployment, rpc, signer, abi, queries)` returns the same wallet API as Cosmos.
The SDK provides `EvmV2Submitter`; deployment owners supply a reviewed `EvmV2AbiAdapter` with:
- An ABI identity matching authenticated deployment configuration.
- Encoding of the exact `VerifiedAuditProof`, without overriding its public effects.
- Exact simulation return validation.
- Successful receipt and deployment-specific proof/effect event validation.

No built-in V2 ABI is guessed from an old Solidity tuple. Removed V1 precompile code is not a fallback.
The sample's `MarooPrivacyAbi` implements the four direct calls in `@maroo-chain/contracts@0.1.0`.
See the [Maroo testnet sample](../app/README.md#maroo-testnet) for historical replay and fresh deposit simulation.

The SDK checks RPC and signer chain IDs, trusted privacy chain identity, sender stability, stale runtime/expiry,
unspent evidence, destination and value. Native deposit value must equal its proof-bound amount/asset and principal;
other privacy calls carry zero value. Helpers use the wallet signer and cannot be handed to a relayer.
Only final withdrawal can use relay handoff; the recipient is independent of the gas payer.

The same sender/value/calldata are simulated before signing. Signed transaction hash is Keccak-256, acceptance
is persisted before polling, and a matching successful receipt with sender/destination is mandatory.
A chain-aware host signer supplies nonce, gas policy and signing implementation.
An ABI adapter is trusted integration code, never selected from untrusted DApp JSON.

Typed note scans and audit runtime queries use the configured common read API; read HTTP paths may keep v1 names.
There is no V1 event/log scan fallback. See [wallet integration](WALLET_API.md) and [validation](VALIDATION_SUMMARY.md).
