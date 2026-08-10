# Clairveil EVM Precompile (KR)

## Context

Clairveil EVM은 내부적으로 Cosmos 기반이지만, 사용자가 보는 wallet surface는 EVM입니다.
Clairveil privacy가 EVM precompile로 노출된다면 Android는 이를 contract/precompile integration처럼
다뤄야 합니다.

Clairveil EVM Android path에서는 Cosmos `MsgDeposit`, `MsgTransfer`, `MsgWithdraw`를 직접 만들지 않습니다.

현재 상태: 현재 Clairveil-compatible Maroo testnet privacy precompile ABI 기준으로 `io.clairveil.evm`에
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

## 현재 Clairveil EVM ABI

SDK는 현재 Clairveil-compatible Maroo testnet privacy precompile ABI를 기준으로 동작합니다. 기본
precompile 주소는 다음과 같습니다.

```text
0x100000000000000000000000000000000000000b
```

현재 tuple signature:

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

Deposit은 payable입니다. 투명 native amount는 EVM transaction value에 실리고, calldata에는
`noteCommitment`, `encryptedNote`, `POST /v1/prover/deposit`에서 받은 canonical deposit proof만
들어갑니다.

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
14 selfViewDisclosureDigest
15 selfViewDisclosurePayload
16 expiresAtUnix
```

Withdraw는 legacy output-note placeholder field를 더 이상 싣지 않습니다. 현재 tuple은 `proof`,
`root`, `nullifier`, `amount`, `recipient`, `chainId`, `expiresAtUnix`입니다.

`*WithAuthorization` entrypoint는 같은 transfer, withdraw, single-proof batch payload를 다음
authorization tuple과 함께 감쌉니다.

```text
effectiveSender
executor
nonce
deadline
authorizationKind
signature
```

이 wrapper가 relayer-payer flow의 EVM ABI boundary입니다. SDK는 authorization tuple packing/decoding을
제공하지만, 어떤 message/digest에 서명할지는 host wallet 또는 relayer protocol이 chain contract에 맞게
정의하고 생성해야 합니다.

Android EVM package는 이 ABI를 named adapter 뒤에서 지원합니다.

```kotlin
class ClairveilEvmPrecompileAbiAdapter : ClairveilPrivacyAbiAdapter
```

`ClairveilEvmConfig.precompileCapabilities`는 설정된 ABI surface가 어떤 state-changing method를
지원하는지 표현합니다.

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

SDK는 precompile 제출 전에 이 flag를 확인합니다. 지원하지 않는 operation은 opaque EVM revert가 아니라
`UNSUPPORTED_OPERATION`으로 실패합니다.

`ClairveilEvmPrivacyCallDecoder.decode`는 EVM transaction input에서 이 field들을 복구할 수 있습니다.
앱은 `userPrivacyPolicy`, `userDisclosureMode`, `preparedUserDisclosure`를
`ClairveilCore.decodeUserDisclosure`에 넘겨 user disclosure를 복호화할 수 있습니다.

## Relayed Withdraw

Relayed withdraw는 target chain과 합의한 relayer contract에 따라 `withdraw` 또는
`withdrawWithAuthorization`을 사용할 수 있습니다. Relayer가 EVM transaction을 sign하고 fee를 냅니다.

```text
user client
  -> selects an exact withdraw note
  -> builds withdraw payload
  -> requests withdraw proof
  -> creates PreparedWithdrawPayload JSON
  -> hands payload to relayer

relayer
  -> validates payload_hash, chain_id, recipient, amount, and expires_at_unix against chainNowUnix
  -> 필요한 경우 chain-defined PrivacyActionAuthorization 첨부
  -> withdraw(...) 또는 withdrawWithAuthorization(...) ABI encode
  -> signs and broadcasts with relayer EVM account
```

Withdraw recipient는 payload의 `recipient`입니다. Relayer address로 대체되지 않습니다.
`chainNowUnix`는 relay submit 직전에 최신 chain block time에서 가져와야 합니다. Relay expiry check에
device local time을 쓰면 안 됩니다. `submitPreparedWithdrawWithAuthorization`은 이미 생성된
authorization을 입력받습니다. SDK가 signed digest를 임의로 정하거나 authorization key를 보관하지
않습니다. 둘 다 chain/wallet protocol 입력입니다.

## Batch Transfer Mode

ABI에는 의도적으로 분리된 두 batch model이 있습니다.

- `singleProofBatchTransfer`: high-level Clairveil 16-input/32-output batch입니다. Android가
  verified-unspent note를 고르고 모든 path를 하나의 current root 기준으로 갱신한 후, 모든 input을
  reservation하고 하나의 prepared payload와 proof를 만들어 `ClairveilEvmClient.batchTransfer`로
  제출합니다.
- `batchTransfer(bytes32, PrivacyTransferRequest[])`: 이미 준비된 여러 2-input/2-output transfer를 묶는
  low-level EVM aggregator입니다. 각 item은 자체 proof와 root를 유지하며
  `submitDirectBatchTransfer`로 제출합니다.

둘 다 authorization variant가 있지만 proof model은 서로 대체할 수 없습니다. Receipt 검증은
single-proof summary event 또는 direct request마다 정확히 하나씩 대응하는
`PrivacyBatchTransferItem`을 요구합니다. Scan 복구는 direct item event를 calldata의 `batchId`, item
index, root와 대조합니다.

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
to = config.privacyPrecompileAddress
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

Transfer와 withdraw calldata는 canonical Cosmos coin string을 사용합니다. 예:
`1000000000000000000<base-denom>`. Deposit은 예외적으로 amount가 EVM transaction value에 실리고,
deposit proof가 그 value를 denom-derived asset ID 및 note commitment에 묶습니다. Host app은 display
unit을 보여줄 수 있지만 SDK payload는 configured base-unit denom을 사용해야 합니다. 2026년 8월에
검증한 public Maroo testnet RPC는 native privacy denom을 `atokrw`로 반환합니다. Local Maroo smoke
chain은 여전히 `aokrw`를 사용할 수 있으므로, local config를 testnet에 그대로 재사용하면 안 됩니다.

같은 live smoke에서 EVM `eth_chainId`는 `450815`였고, withdraw payload validation은 privacy payload
`chainId` 문자열로 `maroo-testnet-1`을 기대했습니다. 두 값은 분리된 config field로 유지해야 합니다.
`evmChainId`는 EVM transaction signing에 쓰이고, `chainId`는 Clairveil privacy payload/proof 안에
묶입니다.

구체적인 EVM deployment:

```text
chainId = configured-evm-chain-id
native symbol = native-token
denom = base-unit denom used by the privacy module
```

이 값들을 `io.clairveil.core`에 bake하지 않습니다. Chain config에 속합니다.

## Chain Deployment Input

- Precompile address. 기본값은 `0x100000000000000000000000000000000000000b`.
- Runtime native privacy denom과 display exponent.
- `privacy_scan`, `nullifiers`, `audit_config`, `asset`, `commitment_paths_at_root` REST/gRPC gateway 제공 여부.
- `/v1/prover/deposit`, `/v1/prover/transfer`, `/v1/prover/withdraw`, `/v1/proofs/batch-transfer` prover endpoint.
- EVM log scanning을 시작할 deployment block 또는 indexer boundary.
- Deployment가 같은 shielded address prefix와 internal account identity model을 유지하는지.
