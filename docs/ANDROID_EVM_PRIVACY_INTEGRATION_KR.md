# Android EVM Privacy Integration Guide

English version: [ANDROID_EVM_PRIVACY_INTEGRATION.md](ANDROID_EVM_PRIVACY_INTEGRATION.md)

이 문서는 `clairveil-android`를 개발자가 전체 구조를 빠르게 이해하고,
EVM precompile 체인에서 privacy 기능을 구현할 때 어떤 레이어가 무엇을 책임지는지
확인하기 위한 가이드입니다.

현재 SDK는 하나의 Android artifact를 전제로 합니다.

```kotlin
implementation("io.clairveil:clairveil-android:0.1.0-alpha01")
```

## 1. 큰 그림

Clairveil privacy는 Android 앱 안에서만 끝나는 기능이 아닙니다. Android SDK, EVM precompile,
Cosmos REST query, ZK prover, 체인 모듈이 같이 움직입니다.

```text
Android app
  - wallet/private key 보유
  - EVM tx 서명
  - endpoint/prover 설정
  - UI state, note cache, balance 표시
        |
        v
clairveil-android AAR
  - note 생성/복호화
  - commitment/nullifier 계산
  - note scan
  - transfer/withdraw planner
  - relayed withdraw payload 준비
  - prover request 생성
  - EVM precompile ABI calldata 생성
  - receipt 검증
        |
        +---- EVM RPC ----> EVM privacy precompile
        |                    - deposit
        |                    - transfer
        |                    - withdraw
        |
        +---- REST -------> /clairveil/privacy/v1/*
        |                    - tree_state
        |                    - events
        |                    - nullifier
        |                    - merkle_path
        |                    - audit_config
        |
        +---- HTTP -------> clairveil-proverd
                             - transfer proof
                             - withdraw proof
```

EVM-facing chain 기준으로 보면 Android 앱은 Ethereum transaction을 보냅니다. 그 tx의 `to` 주소가
privacy precompile이고, node 내부 precompile이 privacy keeper 로직을 실행합니다.

## 2. clairveil-android 내부 패키지 책임

### `io.clairveil.core`

체인과 무관한 privacy 핵심 로직입니다.

주요 파일:

- `ClairveilCore.kt`
- `PrivacyMaterial.kt`
- `Notes.kt`
- `Payloads.kt`
- `Planning.kt`
- `Events.kt`

주요 책임:

- root seed에서 spend/view/disclosure key 파생
- shielded address 생성
- note 생성
- note commitment 계산
- note nullifier 계산
- deposit/transfer note encryption/decryption
- transfer/withdraw payload 구성
- planner 로직

중요 개념:

- **Note**: shielded balance의 조각입니다. 앱이 보는 shielded 잔액은 note들의 합입니다.
- **Commitment**: note를 Merkle tree에 넣기 위한 commitment입니다.
- **Nullifier**: note를 썼다는 것을 체인이 식별하는 값입니다. 같은 nullifier는 한 번만 사용됩니다.
- **Merkle path**: transfer/withdraw proof를 만들 때 note가 tree 안에 있다는 것을 증명하기 위한 path입니다.

### `io.clairveil.evm`

EVM precompile 체인용 클라이언트 레이어입니다. EVM tx로 privacy
기능을 호출하는 체인은 이 패키지를 사용합니다.

주요 파일:

- `ClairveilEvmWalletClient.kt`
- `ClairveilEvmClient.kt`
- `ClairveilEvmPrecompileAbi.kt`
- `ClairveilEvmPrecompileAbiAdapter.kt`
- `EvmAbi.kt`
- `JavaNetEvmRpcClient.kt`
- `EvmPrivacyEventScanner.kt`
- `ClairveilEvmReceiptVerifier.kt`
- `ClairveilEvmSession.kt`

권장 entry point는 `ClairveilEvmWalletClient`입니다. 앱은 일반적으로 이 client만 사용하면 됩니다.

```kotlin
val client = ClairveilEvmWalletClient(
    config = ClairveilEvmWalletConfig(evm = evmConfig),
    rpc = JavaNetEvmRpcClient(evmConfig.rpcUrl),
    signer = appEvmSigner,
    prover = HttpClairveilProverClient(proverEndpoint),
    api = HttpClairveilCosmosApi(evmConfig.toCosmosQueryConfig()),
)
```

`ClairveilEvmClient`는 더 낮은 레벨입니다. submit, receipt verify, event scan 같은 chain operation을
담고 있고, `ClairveilEvmWalletClient`가 내부에서 사용합니다.

### `io.clairveil.cosmos`

REST query adapter입니다. EVM precompile path에서도 tree/nullifier/Merkle/event 조회는
Cosmos REST/gRPC Gateway endpoint를 사용합니다.

주요 파일:

- `CosmosApi.kt`
- `CosmosModels.kt`
- `CosmosAmountParser.kt`

필요한 REST surface:

```text
GET /clairveil/privacy/v1/tree_state
GET /clairveil/privacy/v1/audit_config
POST /clairveil/privacy/v1/privacy_scan
POST /clairveil/privacy/v1/nullifiers
GET /clairveil/privacy/v1/merkle_path/{commitment}
GET /clairveil/privacy/v1/commitment/{commitment}
POST /clairveil/privacy/v1/commitment_paths_at_root
```

Legacy event/nullifier route는 fallback 전용입니다. Typed scan page, validation state, cursor를 atomic하게
commit해야 하며 nullifier query가 실패한 note는 spendable로 취급하면 안 됩니다.

### `io.clairveil.prover`

ZK proof server HTTP client입니다.

주요 파일:

- `HttpClairveilProverClient.kt`
- `ProverJson.kt`
- `ClairveilProverContracts.kt`

사용 endpoint:

```text
GET /healthz
GET /readyz
POST /v1/prover/deposit
POST /v1/prover/transfer
POST /v1/prover/withdraw
POST /v1/proofs/batch-transfer
```

모든 state-changing privacy flow는 해당 proof가 필요합니다. v0.4 deposit response는 JSON shape가
정확하고, commitment가 재계산한 NoteV1 commitment와 같으며, 164-byte BN254 frame이 canonical일 때만
허용합니다. `health()`와 `readiness()`는 runtime route/circuit inventory를 제공하므로 witness를 사용할 수
없는 route로 보내기 전에 실패할 수 있습니다.

### `io.clairveil.storage`

note store 인터페이스와 in-memory 구현입니다. 앱에서 영구 저장을 하고 싶다면 이 개념을 참고해
암호화된 앱 storage에 저장하면 됩니다.

다만 중요한 원칙이 있습니다.

```text
shielded balance는 로컬 캐시만 믿고 계산하면 안 됩니다.
scan 결과와 nullifier used query를 통해 spent 상태를 다시 확정해야 합니다.
```

## 3. EVM precompile ABI 구조

기본 privacy precompile 주소:

```text
0x100000000000000000000000000000000000000b
```

ABI:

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

이 ABI는 `ClairveilEvmPrecompileAbi`와 `ClairveilEvmPrecompileAbiAdapter`에 정의되어 있습니다.
Relayer-payer flow에서는 `*WithAuthorization` adapter method를 사용해야 합니다. 이렇게 해야 submitted
EVM transaction payer는 relayer가 되고, privacy action은 authorization으로 묶인 effective sender 기준으로
검증됩니다.

### Deposit calldata

Deposit은 transparent balance를 shielded pool로 넣고 새 note commitment를 tree에 추가합니다.

입력:

- note commitment
- encrypted note
- deposit proof bytes

흐름:

```text
앱 amount 입력
-> SDK가 note 생성
-> SDK가 commitment/encrypted note 생성
-> SDK가 POST /v1/prover/deposit 요청
-> SDK가 payable deposit ABI calldata 생성
-> 앱 signer가 EVM tx sign
-> eth_sendRawTransaction
-> precompile이 x/privacy deposit 실행
-> tree에 commitment append
-> scan 후 shielded balance 반영
```

Deposit 직후 SDK가 로컬 balance를 임의로 올리면 안 됩니다. 반드시 scan으로 note가 실제 chain event에서
복구되어야 shielded balance에 반영합니다.

Deposit amount는 EVM transaction value에 실립니다. Calldata에는 amount string이 없고, proof가 amount,
denom-derived asset ID, note commitment를 묶습니다.

### Transfer calldata

Transfer는 shielded note를 다른 shielded address로 보내거나, 내 note를 재구성(self-transfer/merge)합니다.

입력:

- proof bytes
- Merkle root
- input nullifiers
- output commitments
- output encrypted notes
- user disclosure fields
- audit disclosure fields

현재 circuit shape:

```text
inputs: 2
outputs: 2
```

그래서 단순히 note 하나만 쓰는 전송이라도 zero helper note나 self-merge가 필요할 수 있습니다.

### Batch transfer calldata

`ClairveilEvmClient.batchTransfer`는 high-level single-proof 16-input/32-output Clairveil flow입니다.
Verified-unspent note를 고르고, 모든 input path를 같은 current root에서 갱신하고, 모든 input을
reservation한 뒤 하나의 batch proof를 요청해 `singleProofBatchTransfer`를 호출합니다.

`submitDirectBatchTransfer`는 `batchTransfer(bytes32, request[])`용 별도 low-level API입니다. 각 item은
자체 proof와 root가 있는 이미 준비된 2-input/2-output transfer입니다. Direct batch를 single-proof
planner 대용으로 사용하면 안 됩니다.

### Withdraw calldata

Withdraw는 shielded note를 transparent address로 꺼냅니다.

입력:

- proof bytes
- Merkle root
- input nullifier
- amount string
- recipient EVM address
- chain id
- expires_at_unix

중요 제약:

```text
withdraw는 exact-match note가 필요합니다.
```

예를 들어 10을 withdraw 하려면 spendable 10 note가 있어야 합니다. 없으면 SDK auto planner가 먼저
self-transfer를 실행해서 exact note를 만들고, 그 다음 withdraw를 실행합니다.

## 4. `ClairveilEvmWalletClient` operation별 동작

### Account/session

앱은 먼저 wallet private key에서 transparent EVM address와 public key를 얻습니다. 그 다음 SDK가
root signing message를 만들고, 앱 signer가 root message에 sign합니다. SDK는 이 root signature로
privacy material과 shielded address를 파생합니다.

앱 관점:

```kotlin
val account = client.deriveAccount(
    transparentPublicKey = publicKey,
    transparentAddress = evmAddress,
)
```


### Deposit

```kotlin
val result = client.deposit(
    account = session.account,
    amount = BaseUnits.of(...),
    memo = "privacy deposit",
)
```

SDK 책임:

- transparent balance precheck
- note 생성
- commitment/encrypted note 생성
- canonical deposit proof request/response 검증
- deposit calldata 생성
- tx broadcast
- receipt에 `PrivacyDeposit` event가 있는지 검증

앱 책임:

- amount 입력
- EVM private key로 tx sign
- tx 결과 UI 표시
- deposit 후 scan 유도

### Scan

```kotlin
val scan = client.scanNotes(
    account = session.account,
    request = ClairveilEvmScanRequest(fromBlock = 0, blockLimit = 9_999),
)
```

SDK scan flow:

```text
REST events query
-> EVM logs fallback
-> REST tx search fallback
-> encrypted note decrypt
-> 내 note만 복구
-> 각 note nullifier 계산
-> /nullifier/{id} 조회
-> isSpent 확정
```

Spent 처리는 chain state가 정답입니다. 클라이언트의 `isSpent`는 UX와 planner input filtering을 위한
로컬 표현입니다.

### Transfer

```kotlin
val result = client.transfer(
    account = session.account,
    recipient = shieldedRecipient,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)
```

SDK 책임:

- stale note 방지용 nullifier preflight
- spendable note 선택
- 필요 시 zero helper deposit
- 필요 시 self-merge
- transfer payload 생성
- prover에 proof 요청
- transfer calldata 생성
- 각 tx broadcast
- spent nullifier 반영
- rescan/merge

앱 책임:

- recipient shielded address 입력
- 최신 scan notes 전달
- auto plan step들을 UI에 보여주기
- 각 on-chain tx sign

User disclosure는 선택 사항입니다. 기본값은 all-private user disclosure입니다. 반면 audit
disclosure는 chain에서 필요로 하므로 `audit_config` 기반으로 항상 구성됩니다.

```kotlin
val publicDisclosure = TransferDisclosureOptions.publicDisclosure(
    TransferDisclosurePolicy.AMOUNT_TO,
)

val recipientEncryptedDisclosure = TransferDisclosureOptions.recipientEncrypted(
    policy = TransferDisclosurePolicy.AMOUNT_FROM,
    targetPubKey = recipientDisclosurePubKey,
)
```

Transfer 호출에 옵션을 넘기면 됩니다.

```kotlin
client.transfer(
    account = session.account,
    recipient = shieldedRecipient,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
    userDisclosureOptions = publicDisclosure,
)
```

지원 policy는 현재 Clairveil wire value와 맞습니다. `ALL_PRIVATE`, `AMOUNT`,
`TO`, `AMOUNT_TO`, `FROM`, `AMOUNT_FROM`, `FROM_TO`, `AMOUNT_FROM_TO`를 사용할 수 있습니다.
지원 user disclosure mode는 `NONE`, `PUBLIC`, `RECIPIENT_ENCRYPTED`입니다. Zero-note 준비나
self-merge 같은 planner helper tx는 all-private로 유지되고, 사용자가 요청한 disclosure는 최종
사용자 transfer에만 적용됩니다.

### Transfer Disclosure 복호화

앱에서 tx history를 보고 transfer disclosure를 확인해야 한다면 EVM transaction input을 읽고,
Clairveil precompile call을 decode한 다음 user disclosure payload를 decode하면 됩니다.

```kotlin
val input = evmRpc.getTransactionInput(txHash)
    ?: error("Transaction input not found")
val call = ClairveilEvmPrivacyCallDecoder.decode(input)
val transfer = call as? ClairveilEvmPrivacyCall.Transfer
    ?: error("Not a Clairveil transfer")

val decoded = ClairveilCore().decodeUserDisclosure(
    policy = transfer.userPrivacyPolicy,
    mode = transfer.userDisclosureMode,
    preparedDisclosure = transfer.preparedUserDisclosure,
    disclosureKey = account.material.disclosureKey,
)
```

`PUBLIC` disclosure는 payload 자체가 plaintext라 별도 key가 필요 없습니다.
`RECIPIENT_ENCRYPTED`는 recipient의 `PrivacyMaterial.disclosureKey`가 필요합니다. 앱은
encrypted disclosure target을 설정할 때 `PrivacyMaterial.disclosurePublicKey?.compressed`를
recipient disclosure public key로 노출할 수 있습니다.

SDK가 복호화하는 대상은 user disclosure입니다. Audit disclosure는 chain `audit_config`에서 받은
audit public key 기반으로 auditor/chain flow를 위해 encode됩니다. Audit private key는 Android wallet
secret이 아니며 SDK가 관리하지 않습니다.

### Withdraw

```kotlin
val result = client.withdraw(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)
```

SDK 책임:

- stale note 방지용 nullifier preflight
- exact-match note 찾기
- exact note가 없으면 self-transfer로 만들기
- withdraw payload 생성
- prover에 proof 요청
- withdraw calldata 생성
- tx broadcast
- receipt에 `PrivacyWithdraw` event가 있는지 검증
- spent nullifier 반영

앱 책임:

- transparent recipient 입력
- 최신 scan notes 전달
- auto plan step들을 UI에 보여주기
- 각 on-chain tx sign

### Relayed Withdraw

Relayed withdraw는 준비와 제출을 분리합니다. Shielded note owner가 최종 withdraw payload를
준비하고, relayer가 자기 transparent EVM signer로 같은 withdraw call을 제출합니다.

```kotlin
val prepared = client.prepareWithdrawForRelay(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
)

val tx = relayerClient.submitPreparedWithdrawAsRelayer(
    payload = prepared.preparedPayload,
    chainNowUnix = latestChainBlockTimeUnix,
)
```

SDK 책임:

- exact withdraw note 찾기 또는 생성
- 사용자의 privacy material로 withdraw payload 구성
- withdraw proof 요청
- canonical `PreparedWithdrawPayload` 생성
- submit 전에 `payload_hash`, `chain_id`, denom, recipient prefix, expiration 검증
- relayer가 제출할 withdraw call ABI encode

앱 또는 relayer service 책임:

- prepared payload를 relayer에게 어떻게 전달할지 결정
- relay submit 직전에 최신 chain block time을 가져와 `chainNowUnix`로 전달
- relay request 인증, rate limit, policy check
- relayer private key를 사용자 wallet 밖에서 관리
- relayer account로 gas 지불
- transparent recipient는 relayer가 아니라 payload의 recipient라는 점을 UI/정책에서 유지

SDK에는 production relay HTTP server가 포함되어 있지 않습니다. Local/dev 앱은 relayer signer를 가진
`ClairveilEvmWalletClient`를 주입해서 테스트할 수 있지만, 운영에서는 보통 backend relayer service가
prepared payload를 검증한 뒤 `submitPreparedWithdrawAsRelayer`를 호출하는 구조가 맞습니다.

### Auto-plan과 Manual Signing

`ClairveilEvmAutoPlanOptions`는 SDK가 최종 transfer/withdraw 전에 helper tx를 만들 수 있는지를
제어합니다.

```kotlin
ClairveilEvmAutoPlanOptions(
    enabled = true,
    autoDummy = true,
    autoSign = true,
)
```

`autoSign=true`이면 `transfer`, `withdraw`, `prepareWithdrawForRelay` 같은 high-level 호출이 필요한
planner step들을 자동으로 제출할 수 있습니다.

`autoSign=false`이면 high-level 호출은 의도적으로 즉시 실패합니다. 앱은 아래처럼 한 번에 한 step만
호출해야 합니다.

```kotlin
val progress = client.executeWithdrawPlanStep(
    account = session.account,
    transparentRecipient = evmAddressOrAccountAddress,
    amount = BaseUnits.of(...),
    scannedNotes = notes,
    autoPlanOptions = ClairveilEvmAutoPlanOptions(
        enabled = true,
        autoDummy = true,
        autoSign = false,
    ),
)
```

SDK는 다음 protocol step을 판단하고 `ClairveilEvmAutoPlanProgress`를 반환합니다. Dialog,
`Sign next step` 버튼, 취소, 재시도, status message 같은 UX는 앱 책임입니다.

## 5. 앱에서 반드시 구현해야 하는 것

### 1. Signer

SDK는 앱의 private key를 직접 소유하지 않습니다. 앱은 `EvmSigner`를 구현해야 합니다.

```kotlin
interface EvmSigner {
    suspend fun address(): String
    suspend fun signTransaction(call: EvmCall): ByteArray
    suspend fun signRootMessage(message: ByteArray): ByteArray
}
```

각 on-chain tx마다 반드시 별도 sign이 필요합니다.

```text
deposit tx sign
transfer tx sign
self-merge tx sign
zero helper deposit tx sign
withdraw tx sign
```

EVM tx 서명 전에는 nonce, gasLimit, fee, to, calldata가 확정되어야 합니다. gasLimit은 signed tx에
포함되므로 sign 후 바꿀 수 없습니다. Host app은 기존 wallet/signing stack을 사용해 `EvmSigner`만
구현하면 됩니다.

### 2. Endpoint configuration

앱은 chain별로 아래 값을 설정해야 합니다.

```text
EVM RPC URL
REST URL
Prover URL
Cosmos chain id
EVM chain id
account prefix
shielded address prefix
denom
decimals
precompile address
gas policy
```

### 3. Note state

앱은 scan 결과인 `recoveredNotes`를 UI state나 storage에 들고 있을 수 있습니다. 하지만 action 전에는
항상 최신 scan 또는 nullifier preflight를 거친 notes를 SDK에 넘겨야 합니다.

프로덕션 저장 시 권장:

- Android Keystore 기반 encrypted storage
- chain id / account / shielded address 별도 keying
- endpoint 변경 시 cache invalidation
- scan from block 0 또는 deployment block 재수행 기능 제공

### 4. Balance 표시

Transparent balance 표시값은 EVM RPC 조회가 실패하면 bank REST로 fallback할 수 있습니다. 하지만
deposit preflight는 더 엄격합니다. EVM precompile tx에서 실제 지불 가능한 native balance는 EVM RPC
balance만 신뢰합니다. Shielded balance는 spendable note들의 합입니다.
`ClairveilEvmRecoveredNote` 기준으로는 `isSpent=false`이면서
`nullifierStatus=VERIFIED_UNSPENT`인 note만 spendable입니다. Unknown nullifier status는 spendable이
아닙니다.

```text
shielded balance = scan으로 복구된 notes 중 isSpent=false이고 nullifierStatus=VERIFIED_UNSPENT인 note 합
```

로컬 deposit 성공만 보고 shielded balance를 올리면 안 됩니다.

### 앱 endpoint 설정 원칙

앱은 아래 endpoint들을 설정으로 받아야 합니다.

```text
EVM RPC: <evm-rpc-url>
REST:    <privacy-rest-url>
Prover:  <prover-url>
```

실기기에서 로컬 노드에 붙는 경우에는 개발자 환경에 맞는 device-visible URL을 사용합니다.
`adb reverse`, 사설 IP, 포트 매핑 같은 값은 SDK 문서에 고정하지 않고 각 개발자의 로컬 실행
문서에서 관리합니다.

## 6. Local Test Environment

로컬 테스트 환경은 SDK가 기대하는 외부 의존성을 확인하기 위한 용도입니다. SDK 문서에서는 특정
머신의 주소, 포트, 작업 디렉터리를 고정하지 않습니다.

구성 요소:

- privacy가 반영된 EVM-compatible chain node
- `/clairveil/privacy/v1/*` REST/gRPC Gateway
- chain/circuit과 호환되는 `clairveil-proverd`
- prover가 사용하는 ZK artifact directory

로컬 테스트 실행 환경은 아래 값을 테스트 대상 앱 또는 통합 테스트에 주입할 수 있어야 합니다.

```text
evmRpcUrl=<evm-rpc-url>
privacyRestUrl=<privacy-rest-url>
proverUrl=<prover-url>
privacyChainId=<chain-id>
nativeDenom=<denom>
```

## 7. Testnet/Mainnet에 붙일 때 체크리스트

EVM testnet/mainnet에 privacy 기능이 실제 반영되면 앱은 endpoint 설정만 바꾸면 되는 구조가
되어야 합니다. 단, 아래 조건이 충족되어야 합니다.

### Chain side

- Privacy precompile이 배포되어 있어야 합니다.
- Precompile address가 SDK config와 일치해야 합니다.
- `x/privacy` module이 포함되어 있어야 합니다.
- REST/gRPC Gateway에 `/clairveil/privacy/v1/*` query가 열려 있어야 합니다.
- `audit_config`에 prover/disclosure에 필요한 audit public key가 있어야 합니다.
- Merkle tree state와 merkle path query가 정상이어야 합니다.
- Nullifier query가 정상이어야 합니다.
- Deposit/transfer/withdraw event가 index되어야 합니다.
- State-changing precompile tx는 direct EOA에서 보내야 합니다. 현재 설정된 precompile은
  forwarding contract와 EIP-7702 delegated EOA code를 거부합니다.
- SDK에 설정한 denom은 chain의 native privacy coin denom과 같아야 합니다. Deposit/withdraw amount는
  native-denom coin string입니다. 2026년 8월에 검증한 public Maroo testnet RPC는 `atokrw`를 사용하며,
  local Maroo smoke chain은 `aokrw`를 사용할 수 있습니다.
- EVM `evmChainId`와 Clairveil privacy `chainId`는 별도 config로 둬야 합니다. 같은 Maroo testnet smoke에서
  EVM은 `450815`, privacy payload는 `maroo-testnet-1`을 사용했습니다.

### Prover side

- 해당 chain/circuit과 호환되는 `clairveil-proverd`가 떠 있어야 합니다.
- Transfer artifact와 withdraw artifact가 모두 있어야 합니다.
- Android 앱에서 접근 가능한 URL이어야 합니다.
- 운영 환경에서는 auth, rate limit, timeout, payload size 제한이 필요합니다.

### Android app side

- EVM RPC URL을 mainnet/testnet endpoint로 변경합니다.
- REST URL을 mainnet/testnet endpoint로 변경합니다.
- Prover URL을 mainnet/testnet prover로 변경합니다.
- `chainId`, `evmChainId`, `denom`, `decimals`, `accountPrefix`, `shieldedPrefix`를 체인 값으로 맞춥니다.
- account root signing message가 chain/account prefix와 일치하는지 확인합니다.
- 기존 local cache는 chain id가 다르면 반드시 분리하거나 초기화합니다.
- scan은 deployment block 또는 0부터 다시 수행할 수 있어야 합니다.

## 8. Gas / fee 정책

SDK는 chain 전체 또는 operation별 gasLimit을 결정하지 않습니다. `EvmCall.gasLimit`은 nullable이고,
SDK가 생성한 precompile call은 호출자가 명시적으로 넣지 않는 한 null 상태로 signer에 전달됩니다.
Host app의 signer가 tx별로 gas를 estimate한 뒤 최종 EVM tx를 서명해야 합니다.

프로덕션 권장 구조:

```text
payload/proof 생성
-> ABI calldata 생성
-> eth_estimateGas
-> estimate * 1.2 같은 buffer 적용
-> fee data 조회
-> nonce/gas/fee 확정
-> EVM tx sign
-> broadcast
```

fee는 chain 정책에 따라 다릅니다.

- Legacy chain: `eth_gasPrice`
- EIP-1559 chain: `eth_feeHistory`, `eth_maxPriorityFeePerGas`, latest block base fee

중요한 점:

```text
gas fee가 0이어도 gasLimit은 충분해야 합니다.
gasLimit이 부족하면 tx는 out-of-gas로 실패합니다.
```

## 9. 보안/운영 주의점

### Private key

SDK는 private key를 직접 관리하지 않습니다. 앱이 기존 wallet stack으로 private key를 보유하고,
`EvmSigner`만 SDK에 제공합니다.

### Prover payload

Transfer/withdraw proof 생성에는 note witness 성격의 데이터가 prover로 전달됩니다. 운영에서 remote
prover를 쓸 경우 payload 민감도, TLS, auth, logging policy를 반드시 정해야 합니다.

### Note cache

Note cache는 편의 기능입니다. 최종 truth는 chain event와 nullifier set입니다. 앱 재시작 후에도
scan/nullifier 조회로 spent 상태를 다시 맞춰야 합니다.

### Endpoint mismatch

Local, testnet, mainnet을 바꿔가며 테스트하면 stale note가 쉽게 생깁니다. Chain id나 endpoint가
바뀌면 notes를 재스캔하고, 필요하면 cache를 지워야 합니다.

## 10. 흔한 문제와 원인

### Scan 했는데 spent=false로 보임

원인 후보:

- withdraw event를 scan하지 못함
- `/nullifier/{id}` REST query가 닫혀 있음
- 다른 endpoint의 note cache를 보고 있음
- scan range가 해당 tx block을 포함하지 않음

현재 SDK는 scan 후 각 recovered note nullifier를 query해 spent를 확정합니다. 그래도 false면 REST
endpoint와 scan range를 먼저 확인해야 합니다.

### EVM transaction reverted

원인 후보:

- nullifier already used
- Merkle root/path mismatch
- proof mismatch
- recipient/amount/chain id mismatch
- out-of-gas

out-of-gas는 receipt의 `gasUsed`가 tx `gas`와 정확히 같고, 같은 calldata `eth_call`은 성공하는 형태로
나오는 경우가 많습니다.

일부 EVM-compatible chain은 native precompile 실패 원인을 표준 EVM revert data가 아니라 chain-specific
tx log에만 노출합니다. `JavaNetEvmRpcClient`는 선택적으로 `EvmTransactionFailureResolver`를 받을 수
있으므로, host app은 chain adapter에서 더 자세한 실패 원인을 붙일 수 있고 SDK는 chain-neutral 구조를
유지할 수 있습니다.

### Withdraw가 바로 안 되고 transfer가 먼저 나감

정상일 수 있습니다. Withdraw는 exact-match note가 필요합니다. SDK auto planner가 정확한 금액 note를
만들기 위해 self-transfer를 먼저 보낼 수 있습니다.

### Deposit 후 shielded balance가 바로 안 늘어남

정상입니다. Deposit은 transparent -> shielded pool tx이고, 앱 shielded balance는 scan으로 note를
복구한 뒤 증가해야 합니다.

## 11. 개발자가 기억할 핵심

```text
1. 앱은 private key와 EVM tx signing을 책임진다.
2. SDK는 privacy note/payload/prover/precompile calldata를 책임진다.
3. 체인은 commitment tree와 nullifier set의 최종 truth다.
4. shielded balance는 scan으로만 확정한다.
5. transfer/withdraw는 proof server가 필요하다.
6. withdraw는 exact-match note가 필요해서 내부 self-transfer가 선행될 수 있다.
7. 각 on-chain tx는 매번 별도 sign이 필요하다.
8. relayed withdraw는 user client가 준비하고 relayer signer가 제출한다.
9. relayer 지원은 제품/backend 계약이 필요하고, SDK는 payload와 submit helper를 제공한다.
10. gasLimit은 tx별 estimate 기반으로 잡는 것이 맞다.
11. mainnet/testnet 전환 시 endpoint/chain id/denom/cache를 반드시 분리한다.
12. 설정된 EVM privacy precompile call은 chain이 다른 sender model을 명시적으로 지원하지 않는 한 direct EOA signer가 필요하다.
```
