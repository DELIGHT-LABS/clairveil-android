# Clairveil EVM Precompile

## Context

Clairveil EVM is Cosmos-based internally, but the user-facing wallet surface is EVM.
If Clairveil privacy is exposed through an EVM precompile, Android should treat it like a contract/precompile integration.

Do not build Cosmos `MsgDeposit`, `MsgTransfer`, or `MsgWithdraw` in the Clairveil EVM Android path.

Status: implemented under `io.clairveil.evm` for the current Clairveil-compatible Maroo testnet
privacy precompile ABI. State-changing privacy operations are submitted through EVM calldata; tree,
Merkle, nullifier, audit-config, and normalized event scanning use the Cosmos REST query surface.

Compatibility baseline: this Android implementation targets the configured Clairveil EVM privacy
precompile ABI. Chain-specific deployment details such as chain-id, denom, precompile address,
deployment block, and feature support must come from `ClairveilEvmConfig`, not from hard-coded chain
names.

## Clairveil EVM Flow

```text
Android wallet
  -> derive privacy account from EVM wallet signature
  -> build note/proof/disclosure payload
  -> ABI encode precompile call
  -> sign EVM transaction
  -> eth_sendRawTransaction
  -> scan receipt/logs
```

## What Can Be Built Now

The SDK can safely define interfaces and config models now:

```kotlin
interface ClairveilEvmRpc {
    suspend fun call(request: EvmCallRequest): ByteArray
    suspend fun getLogs(request: EvmLogRequest): List<EvmLog>
    suspend fun sendRawTransaction(rawTx: ByteArray): EvmTxHash
}

interface ClairveilEvmSigner {
    suspend fun address(): EvmAddress
    suspend fun signPersonalMessage(message: ByteArray): ByteArray
    suspend fun signTypedData(typedDataJson: String): ByteArray
    suspend fun signTransaction(tx: EvmTransactionRequest): ByteArray
}

interface ClairveilPrivacyAbiAdapter {
    fun encodeDeposit(request: EvmDepositRequest): ByteArray
    fun encodeTransfer(request: EvmTransferRequest): ByteArray
    fun encodeWithdraw(request: EvmWithdrawRequest): ByteArray
    fun decodePrivacyLog(log: EvmLog): NormalizedPrivacyEvent?
}
```

The Clairveil EVM ABI adapter now locks selectors and event topics for the current precompile contract.

Configured precompile calls have two important operational constraints:

- State-changing calls must be direct EOA transactions. The current precompile rejects forwarding
  contracts and EIP-7702 delegated EOA code.
- Deposit and withdraw amounts must use the chain's native privacy denom. The SDK denom should match
  that native coin string.

## Current Clairveil EVM ABI

The SDK tracks the current Clairveil-compatible Maroo testnet privacy precompile ABI. The default
precompile address is:

```text
0x100000000000000000000000000000000000000b
```

Current tuple signatures:

```text
deposit((bytes,bytes,bytes))
transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64))
transferWithAuthorization((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))
withdraw((bytes,bytes,bytes,string,address,string,uint64))
withdrawWithAuthorization((bytes,bytes,bytes,string,address,string,uint64),(address,address,uint256,uint64,uint8,bytes))
batchTransfer(bytes32,(bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64)[])
batchTransferWithAuthorization(bytes32,((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes,bytes,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))[])
singleProofBatchTransfer((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64))
singleProofBatchTransferWithAuthorization((bytes,bytes,bytes[],(bytes,bytes,bytes,uint32,uint8,bytes,bytes,bytes,bytes,bytes,bytes)[],string,uint64,bytes,uint64),(address,address,uint256,uint64,uint8,bytes))
```

Deposit is payable. The native transparent amount is carried by EVM transaction value, while calldata
contains only `noteCommitment`, `encryptedNote`, and the canonical deposit proof returned by
`POST /v1/prover/deposit`.

Current transfer tuple components:

```text
0  proof
1  root
2  nullifiers
3  commitments
4  encryptedNotes
5  viewTags
6  userPrivacyPolicy
7  userDisclosureDigest
8  userDisclosureMode
9  userDisclosureTargetPubKey
10 userDisclosurePayload
11 auditDisclosureDigest
12 auditDisclosureTargetPubKey
13 auditDisclosurePayload
14 selfViewDisclosureDigest
15 selfViewDisclosurePayload
16 expiresAtUnix
```

Withdraw no longer carries legacy output-note placeholder fields. The current tuple is
`proof`, `root`, `nullifier`, `amount`, `recipient`, `chainId`, `expiresAtUnix`.

The `*WithAuthorization` entrypoints wrap the same transfer, withdraw, or single-proof batch payload
with:

```text
effectiveSender
executor
nonce
deadline
authorizationKind
signature
```

These wrappers are the EVM ABI boundary for relayer-payer flows. The SDK packs and decodes the
authorization tuple, but the host wallet or relayer protocol must still define and produce the
correct authorization signature.

The Android EVM package supports that ABI behind a named adapter:

```kotlin
class ClairveilEvmPrecompileAbiAdapter : ClairveilPrivacyAbiAdapter
```

`ClairveilEvmConfig.precompileCapabilities` describes which state-changing methods the configured
ABI surface supports:

```kotlin
data class ClairveilEvmPrecompileCapabilities(
    val depositProofAbiEnabled: Boolean = true,
    val transferEnabled: Boolean = true,
    val withdrawEnabled: Boolean = true,
    val relayedWithdrawEnabled: Boolean = true,
    val batchTransferEnabled: Boolean = true,
    val selfViewDisclosureEnabled: Boolean = true
)
```

The SDK checks these flags before precompile submission so unsupported operations fail with
`UNSUPPORTED_OPERATION` instead of surfacing as opaque EVM reverts.

`ClairveilEvmPrivacyCallDecoder.decode` can recover those fields from EVM transaction input.
Apps can then pass `userPrivacyPolicy`, `userDisclosureMode`, and `preparedUserDisclosure` to
`ClairveilCore.decodeUserDisclosure`.

## Relayed Withdraw

Relayed withdraw can use either `withdraw` or `withdrawWithAuthorization`, according to the relayer
contract agreed by the target chain. The relayer signs and pays for the EVM transaction:

```text
user client
  -> selects an exact withdraw note
  -> builds withdraw payload
  -> requests withdraw proof
  -> creates PreparedWithdrawPayload JSON
  -> hands payload to relayer

relayer
  -> validates payload_hash, chain_id, recipient, amount, and expires_at_unix against chainNowUnix
  -> optionally attaches a chain-defined PrivacyActionAuthorization
  -> ABI-encodes withdraw(...) or withdrawWithAuthorization(...)
  -> signs and broadcasts with relayer EVM account
```

The withdraw recipient is the payload `recipient`. It is not replaced with the relayer address.
`chainNowUnix` must come from the latest chain block time immediately before relay submission. Do
not use local device time for relay expiry checks. `submitPreparedWithdrawWithAuthorization` accepts
an already produced authorization. The SDK does not invent the signed digest or custody its key;
those are chain/wallet protocol inputs.

## Batch Transfer Modes

The ABI exposes two deliberately separate batch models:

- `singleProofBatchTransfer`: the high-level Clairveil 16-input/32-output batch. Android selects
  verified-unspent notes, refreshes all paths at one current root, reserves every input, builds one
  prepared payload, requests one proof, and submits it through `ClairveilEvmClient.batchTransfer`.
- `batchTransfer(bytes32, PrivacyTransferRequest[])`: a low-level EVM aggregator for multiple
  already prepared two-input/two-output transfers. Each item keeps its own proof and root and is
  submitted through `submitDirectBatchTransfer`.

Both have authorization variants, but the proof models are not interchangeable. Receipt
verification requires the single-proof summary event or exactly one matching
`PrivacyBatchTransferItem` per direct request. Scan recovery binds direct item events to calldata by
`batchId`, item index, and root.

## Android Transaction Model

```kotlin
data class ClairveilEvmConfig(
    val rpcUrl: String,
    val restEndpoint: String,
    val chainId: String,
    val evmChainId: Long?,
    val accountPrefix: String,
    val shieldedAddressPrefix: String,
    val denom: String,
    val displayExponent: Int,
    val privacyPrecompileAddress: String,
    val deploymentBlock: Long = 0,
)
```

The public ABI adapter converts core privacy payloads into `EvmCall`, which contains the
precompile `to` address, calldata, value, gas limit, and fee fields required by the host signer.
Historical transaction input can be decoded back into `ClairveilEvmPrivacyCall` for inspection.

ABI calldata:

```kotlin
val call = abiAdapter.encodeDeposit(request)
val rawTransaction = signer.signTransaction(call)
```

EVM tx:

```text
to = config.privacyPrecompileAddress
value = deposit native amount, if payable
data = ABI encoded call
chainId = configured chain id
```

## Current host Android app Fit

`host Android app` already has useful EVM primitives:

- chain-aware `EvmRpcClient` with `eth_call`.
- `EvmTransactionService` for gas, nonce, broadcast, receipt.
- `EvmSigningService` for EVM transaction signing.
- WalletConnect path that already understands `to`, `value`, and `data`.

The Clairveil EVM package should integrate by adapter, not by forcing a new RPC stack.

```kotlin
class EvmRpcAdapter(
    private val evmRpcClient: EvmRpcClient,
) : ClairveilEvmRpc
```

```kotlin
class EvmSignerAdapter(
    private val signingService: EvmSigningService,
) : ClairveilEvmSigner
```

## Key Derivation Difference

Cosmos prototype:

```text
compressed secp256k1 pubkey
  -> clair1 address
  -> root signing message
  -> privacy material
```

Clairveil EVM:

```text
EVM address 0x...
  -> finalized EIP-191 personal_sign or EIP-712 typed data contract
  -> privacy material
```

The root message must be versioned and fixture-tested:

```text
Clairveil EVM Privacy Root v1
evmAddress: 0x...
chainId: configured-evm-chain-id
precompile: 0x...
purpose: derive shielded account
```

The exact format must be stable because it controls address/key derivation.
Changing this later changes shielded addresses and note ownership.

Until EVM precompile fixtures exist, do not replace the existing Clairveil `clairveil-root-v1` derivation
contract inside `io.clairveil.core`. Add Clairveil EVM as an explicit scheme:

```kotlin
sealed interface ClairveilRootSigningScheme {
    data object CosmosRootV1 : ClairveilRootSigningScheme
    data class ClairveilEvmRootV1(...) : ClairveilRootSigningScheme
}
```

## Note Scanning

Cosmos local prototype scans LCD privacy events.

The EVM client should scan:

- `eth_getLogs` from `deploymentBlock`.
- Or a Blockscout or a custom indexer.

The scan cursor should be:

```kotlin
data class EvmScanCursor(
    val blockNumber: Long,
    val logIndex: Int,
)
```

not Cosmos page/height.

The EVM log schema must provide enough data to recover the same normalized events used by core:

```text
deposit:
  commitment
  encrypted_note
  height/block
  tx hash

shielded_transfer:
  nullifiers
  commitments
  cipher_text_1
  cipher_text_2
  disclosure fields
  height/block
  tx hash
```

## Amount Handling

Transfer and withdraw calldata use canonical Cosmos coin strings, for example
`1000000000000000000<base-denom>`. Deposit is the exception: the amount is carried by EVM
transaction value, and the deposit proof binds that value to the denom-derived asset ID and note
commitment. The host app may show display units, but SDK payloads must use the configured base-unit
denom. The public Maroo testnet RPC validated in August 2026 reports `atokrw` as the native privacy
denom; local Maroo smoke chains may still use `aokrw`, so apps must not reuse local config on
testnet.

The same live smoke reported EVM `eth_chainId = 450815`, while withdraw payload validation expected
the privacy payload `chainId` string `maroo-testnet-1`. Keep these as separate config fields:
`evmChainId` is used for EVM transaction signing, and `chainId` is bound inside Clairveil privacy
payloads/proofs.

For a concrete EVM deployment:

```text
chainId = configured-evm-chain-id
native symbol = native-token
denom = base-unit denom used by the privacy module
```

Do not bake these values into `io.clairveil.core`. They are chain config.

## Chain Deployment Inputs

- Precompile address, defaulting to `0x100000000000000000000000000000000000000b`.
- Runtime native privacy denom and display exponent.
- REST/gRPC gateway availability for `privacy_scan`, `nullifiers`, `audit_config`, `asset` and
  `commitment_paths_at_root` queries.
- Prover endpoint exposing `/v1/prover/deposit`, `/v1/prover/transfer`, `/v1/prover/withdraw`, and
  `/v1/proofs/batch-transfer`.
- Deployment block or indexer boundary for EVM log scanning.
- Whether root signing uses EIP-191, EIP-712, or another wallet flow.
- Whether the deployment keeps the same shielded address prefix and internal account identity model.
