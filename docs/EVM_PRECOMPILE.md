# Clairveil EVM Precompile

## Context

Clairveil EVM is Cosmos-based internally, but the user-facing wallet surface is EVM.
If Clairveil privacy is exposed through an EVM precompile, Android should treat it like a contract/precompile integration.

Do not build Cosmos `MsgDeposit`, `MsgTransfer`, or `MsgWithdraw` in the Clairveil EVM Android path.

Status: implemented under `io.clairveil.evm` for the Clairveil EVM `private/introduce-privacy`
precompile ABI. State-changing privacy operations are submitted through EVM calldata; tree,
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

## Reference ABI Versus Clairveil EVM ABI

The public `clairveiljs` repository already contains a reference EVM transport for a
Clairveil-compatible `IPrivacy` precompile. That reference is useful for tests, but it is not
automatically the Clairveil EVM production contract.

Reference `clairveiljs` tuple signatures:

```text
deposit((string,bytes,bytes))
transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes))
withdraw((bytes,bytes,bytes,bytes,bytes,string,address,string,uint64))
```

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
```

The EVM tuple intentionally does not carry Cosmos `self_view_disclosure_*` fields. Android rejects an
EVM transfer payload that contains self-view disclosure bytes instead of silently dropping them. Build
EVM transfer payloads with self-view disclosure disabled; Cosmos transfer payloads may include it.

The Android EVM package supports that ABI behind a named adapter:

```kotlin
class ClairveilEvmPrecompileAbiAdapter : ClairveilPrivacyAbiAdapter
```

`ClairveilEvmConfig.precompileCapabilities` describes which state-changing methods the configured
ABI surface supports:

```kotlin
data class ClairveilEvmPrecompileCapabilities(
    val depositProofAbiEnabled: Boolean = false,
    val transferEnabled: Boolean = true,
    val withdrawEnabled: Boolean = true,
    val relayedWithdrawEnabled: Boolean = true,
    val batchTransferEnabled: Boolean = false,
    val selfViewDisclosureEnabled: Boolean = false
)
```

The SDK checks these flags before precompile submission so unsupported operations fail with
`UNSUPPORTED_OPERATION` instead of surfacing as opaque EVM reverts.

`ClairveilEvmPrivacyCallDecoder.decode` can recover those fields from EVM transaction input.
Apps can then pass `userPrivacyPolicy`, `userDisclosureMode`, and `preparedUserDisclosure` to
`ClairveilCore.decodeUserDisclosure`.

## Relayed Withdraw

Relayed withdraw uses the same `withdraw` precompile method. The difference is who submits the EVM
transaction:

```text
user client
  -> selects an exact withdraw note
  -> builds withdraw payload
  -> requests withdraw proof
  -> creates PreparedWithdrawPayload JSON
  -> hands payload to relayer

relayer
  -> validates payload_hash, chain_id, recipient, amount, and expires_at_unix against chainNowUnix
  -> ABI-encodes withdraw(...)
  -> signs and broadcasts with relayer EVM account
```

The withdraw recipient is the payload `recipient`. It is not replaced with the relayer address.
`chainNowUnix` must come from the latest chain block time immediately before relay submission. Do
not use local device time for relay expiry checks.
`ClairveilEvmPrecompileAbiAdapter.encodePreparedWithdraw` fills the legacy tuple placeholder fields
with zero bytes because the current Solidity-facing request struct still contains them, while
Cosmos `MsgWithdraw` itself has those fields reserved and does not create an output note.

## Possible Final Precompile Shape

Final ABI must come from the chain team. Do not treat this as a contract. A possible simpler shape:

```solidity
function deposit(bytes32 commitment, bytes encryptedNote) payable;
function transfer(
    bytes proof,
    bytes32 root,
    bytes32[] nullifiers,
    bytes32[] commitments,
    bytes[] encryptedNotes,
    bytes disclosure
);
function withdraw(
    bytes proof,
    bytes32 root,
    bytes32 nullifier,
    uint256 amount,
    address recipient,
    uint64 expiresAt
);

function treeState() view returns (...);
function merklePath(bytes32 commitment) view returns (...);
function nullifierUsed(bytes32 nullifier) view returns (bool);
```

Events are required for note scanning:

```solidity
event Deposit(address indexed sender, bytes32 commitment, bytes encryptedNote);
event ShieldedTransfer(address indexed sender, bytes32[] nullifiers, bytes32[] commitments, bytes[] encryptedNotes, bytes disclosure);
event Withdraw(address indexed sender, address indexed recipient, bytes32 nullifier, uint256 amount);
```

If Clairveil EVM uses the reference tuple ABI instead, Android should implement the tuple ABI exactly
instead of this simplified shape.

## Android Transaction Model

```kotlin
data class ClairveilEvmConfig(
    val chainId: Long,
    val rpcUrl: String,
    val precompileAddress: String,
    val nativeSymbol: String,
    val decimals: Int,
    val deploymentBlock: Long,
    val abiMode: ClairveilEvmAbiMode,
    val rootSigningScheme: ClairveilRootSigningScheme,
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
to = config.precompileAddress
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

The current tuple ABI uses canonical Cosmos coin strings in calldata, for example
`1000000000000000000aokrw`. The host app may show display units, but SDK calldata must use the
configured base-unit denom.

For a concrete EVM deployment:

```text
chainId = configured-evm-chain-id
native symbol = native-token
denom = base-unit denom used by the privacy module
```

Do not bake these values into `io.clairveil.core`. They are chain config.

## Open Questions for Chain Team

- Exact precompile address.
- Final ABI.
- Whether deposit uses `msg.value` or calldata amount.
- Event schema for note scanning.
- Whether Merkle paths are available through `eth_call`.
- Whether a dedicated indexer will exist.
- Exact circuit payload hash format for EVM withdraw recipient bytes.
- Whether proof verifier accepts the same payload hash as current Cosmos module.
- Whether the reference `clairveiljs` tuple ABI is the target, or the deployment defines a different ABI.
- Whether root signing uses EIP-191, EIP-712, or another wallet flow.
- Whether the deployment keeps the same shielded address prefix and internal account identity model.
