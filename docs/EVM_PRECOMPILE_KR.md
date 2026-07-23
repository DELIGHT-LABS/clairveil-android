# Clairveil EVM Precompile (KR)

## Context

Clairveil EVM은 내부적으로 Cosmos 기반이지만, 사용자가 보는 wallet surface는 EVM입니다.
Clairveil privacy가 EVM precompile로 노출된다면 Android는 이를 contract/precompile integration처럼
다뤄야 합니다.

Clairveil EVM Android path에서는 Cosmos `MsgDeposit`, `MsgTransfer`, `MsgWithdraw`를 직접 만들지 않습니다.

현재 상태: Clairveil EVM `private/introduce-privacy` precompile ABI 기준으로 `io.clairveil.evm`에
구현되어 있습니다. State-changing privacy operation은 EVM calldata로 제출하고, tree, Merkle,
nullifier, audit-config, normalized event scanning은 Cosmos REST query surface를 사용합니다.

Compatibility baseline: Android 구현은 설정된 Clairveil EVM privacy precompile ABI를 기준으로 합니다.
chain-id, denom, precompile address, deployment block, feature support 같은 chain-specific deployment
detail은 hard-coded chain name이 아니라 `ClairveilEvmConfig`에서 와야 합니다.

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

## 지금 만들 수 있는 것

SDK는 interface와 config model을 안전하게 정의할 수 있습니다.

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

Clairveil EVM ABI adapter는 현재 precompile contract의 selector와 event topic을 고정합니다.

설정된 precompile call에는 중요한 operational constraint가 있습니다.

- State-changing call은 direct EOA transaction이어야 합니다. 현재 precompile은 forwarding contract와
  EIP-7702 delegated EOA code를 거부합니다.
- Deposit/withdraw amount는 chain의 native privacy denom을 사용해야 합니다. SDK denom은 그 native
  coin string과 일치해야 합니다.

## Reference ABI와 Clairveil EVM ABI

Public `clairveiljs` repository에는 Clairveil-compatible `IPrivacy` precompile용 reference EVM transport가
이미 있습니다. 이 reference는 test에 유용하지만, Clairveil EVM production contract와 자동으로 동일하다는
의미는 아닙니다.

Reference `clairveiljs` tuple signature:

```text
deposit((string,bytes,bytes))
transfer((bytes,bytes,bytes[],bytes[],bytes[],bytes[],uint32,bytes,uint8,bytes,bytes,bytes,bytes,bytes))
withdraw((bytes,bytes,bytes,bytes,bytes,string,address,string,uint64))
```

현재 transfer tuple component:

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

EVM tuple은 Cosmos `self_view_disclosure_*` field를 의도적으로 싣지 않습니다. Android는 self-view
disclosure bytes가 들어있는 EVM transfer payload를 조용히 버리지 않고 실패시킵니다. EVM transfer
payload는 self-view disclosure를 끄고 만들고, Cosmos transfer payload에서는 사용할 수 있습니다.

Android EVM package는 이 ABI를 named adapter 뒤에서 지원합니다.

```kotlin
class ClairveilEvmPrecompileAbiAdapter : ClairveilPrivacyAbiAdapter
```

`ClairveilEvmConfig.precompileCapabilities`는 설정된 ABI surface가 어떤 state-changing method를
지원하는지 표현합니다.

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

SDK는 precompile 제출 전에 이 flag를 확인합니다. 지원하지 않는 operation은 opaque EVM revert가 아니라
`UNSUPPORTED_OPERATION`으로 실패합니다.

`ClairveilEvmPrivacyCallDecoder.decode`는 EVM transaction input에서 이 field들을 복구할 수 있습니다.
앱은 `userPrivacyPolicy`, `userDisclosureMode`, `preparedUserDisclosure`를
`ClairveilCore.decodeUserDisclosure`에 넘겨 user disclosure를 복호화할 수 있습니다.

## Relayed Withdraw

Relayed withdraw는 같은 `withdraw` precompile method를 사용합니다. 차이는 EVM transaction을 제출하는
주체입니다.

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

Withdraw recipient는 payload의 `recipient`입니다. Relayer address로 대체되지 않습니다.
`chainNowUnix`는 relay submit 직전에 최신 chain block time에서 가져와야 합니다. Relay expiry check에
device local time을 쓰면 안 됩니다.
`ClairveilEvmPrecompileAbiAdapter.encodePreparedWithdraw`는 현재 Solidity-facing request struct에 남아 있는
legacy tuple placeholder field를 zero bytes로 채웁니다. Cosmos `MsgWithdraw` 자체에는 해당 field가
reserved되어 있고 output note를 만들지 않습니다.

## 가능한 최종 Precompile Shape

최종 ABI는 chain team에서 확정해야 합니다. 아래를 contract로 간주하지 않습니다. 가능한 더 단순한 형태의
예시는 다음과 같습니다.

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

Note scanning에는 event가 필요합니다.

```solidity
event Deposit(address indexed sender, bytes32 commitment, bytes encryptedNote);
event ShieldedTransfer(address indexed sender, bytes32[] nullifiers, bytes32[] commitments, bytes[] encryptedNotes, bytes disclosure);
event Withdraw(address indexed sender, address indexed recipient, bytes32 nullifier, uint256 amount);
```

Clairveil EVM이 reference tuple ABI를 사용한다면, Android는 단순화된 형태가 아니라 tuple ABI를 정확히
구현해야 합니다.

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

Public ABI adapter는 core privacy payload를 `EvmCall`로 변환합니다. `EvmCall`은 host signer가 필요로 하는
precompile `to` address, calldata, value, gas limit, fee field를 포함합니다. 과거 transaction input은
inspection을 위해 `ClairveilEvmPrivacyCall`로 다시 decode할 수 있습니다.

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

`host Android app`에는 이미 유용한 EVM primitive가 있습니다.

- chain-aware `EvmRpcClient` with `eth_call`.
- `EvmTransactionService` for gas, nonce, broadcast, receipt.
- `EvmSigningService` for EVM transaction signing.
- WalletConnect path that already understands `to`, `value`, and `data`.

Clairveil EVM package는 새로운 RPC stack을 강제하지 않고 adapter로 통합해야 합니다.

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

Root message는 versioned이고 fixture-tested여야 합니다.

```text
Clairveil EVM Privacy Root v1
evmAddress: 0x...
chainId: configured-evm-chain-id
precompile: 0x...
purpose: derive shielded account
```

정확한 format은 stable해야 합니다. 이 format은 address/key derivation을 제어하므로 나중에 바꾸면
shielded address와 note ownership이 달라집니다.

EVM precompile fixture가 생기기 전까지는 `io.clairveil.core` 안의 기존 Clairveil `clairveil-root-v1`
derivation contract를 대체하지 않습니다. Clairveil EVM은 명시적인 scheme으로 추가합니다.

```kotlin
sealed interface ClairveilRootSigningScheme {
    data object CosmosRootV1 : ClairveilRootSigningScheme
    data class ClairveilEvmRootV1(...) : ClairveilRootSigningScheme
}
```

## Note Scanning

Cosmos local prototype은 LCD privacy event를 scan합니다.

EVM client는 아래 중 하나를 scan해야 합니다.

- `eth_getLogs` from `deploymentBlock`.
- Or a Blockscout or a custom indexer.

Scan cursor는 Cosmos page/height가 아니라 아래 형태여야 합니다.

```kotlin
data class EvmScanCursor(
    val blockNumber: Long,
    val logIndex: Int,
)
```

EVM log schema는 core가 사용하는 동일한 normalized event를 복구할 수 있을 만큼 충분한 데이터를 제공해야 합니다.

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

현재 tuple ABI는 calldata 안에서 canonical Cosmos coin string을 사용합니다. 예:
`1000000000000000000aokrw`. Host app은 display unit을 보여줄 수 있지만 SDK calldata는 configured
base-unit denom을 사용해야 합니다.

구체적인 EVM deployment:

```text
chainId = configured-evm-chain-id
native symbol = native-token
denom = base-unit denom used by the privacy module
```

이 값들을 `io.clairveil.core`에 bake하지 않습니다. Chain config에 속합니다.

## Chain Team에게 남은 질문

- Exact precompile address.
- Final ABI.
- Deposit이 `msg.value`를 쓰는지 calldata amount를 쓰는지.
- Note scanning용 event schema.
- Merkle path를 `eth_call`로 얻을 수 있는지.
- Dedicated indexer가 있는지.
- EVM withdraw recipient bytes용 exact circuit payload hash format.
- Proof verifier가 current Cosmos module과 같은 payload hash를 받는지.
- Reference `clairveiljs` tuple ABI가 target인지, deployment가 다른 ABI를 정의하는지.
- Root signing이 EIP-191, EIP-712, 또는 다른 wallet flow를 쓰는지.
- Deployment가 같은 shielded address prefix와 internal account identity model을 유지하는지.
