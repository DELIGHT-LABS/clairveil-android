# 지갑 연동

## 계약

실행 대상은 Clairveil v0.6.1 V2 audit-field 계약 하나입니다. 과거 V1 privacy wire 규격은 지원하지 않습니다.
현재 회로 ID·해시 도메인·커서 이름에 남은 v1 표기는 실제 프로토콜 값이므로 그대로 유지합니다.

Cosmos/EVM client는 제출 어댑터를 제공하고 동일한 `ClairveilWallet`을 반환합니다.
일반 앱에서 snapshot, PI23, 출력 blinding, witness, reservation과 proof session을 직접 조립하지 않습니다.
검토된 어댑터와 특수 연동을 위한 저수준 port는 유지합니다.

실행되는 예시: [조회만 연결하기](../app/src/test/java/io/clairveil/sample/preflight/SampleLocalProfileTest.kt), [signer·저장소 연결](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt), [영속 거래 기록](../app/src/main/java/io/clairveil/sample/data/SampleJournal.kt), [단계별 승인과 릴레이](../app/src/main/java/io/clairveil/sample/wallet/SampleTransactionRunner.kt).

## 1. 기존 월렛 계정 연결하기

이 저장소 안에서는 `implementation(project(":clairveil"))`, Maven을 쓰는 앱에서는 `implementation("io.clairveil:clairveil-android:<배포된 버전>")`을 추가합니다. 프로토콜 버전과 Maven 배포 버전은 별개입니다.

| 준비할 값 | 어디서 가져오나요? |
| --- | --- |
| `V2RuntimeTrust(chainId, networkNonce, initialHeight, circuitIdentity)` | 인증된 네트워크 배포 설정입니다. nonce는 네트워크를 구분하고 identity는 4개 회로를 고정합니다. 지금 검증하려는 노드나 Prover의 응답으로 신뢰 기준을 만들지 않습니다. |
| `restEndpoint`, `asset` | 앱의 네트워크 설정에서 가져온 REST **origin**과 `AssetId(체인의 정식 denom)`입니다. 화면용 심볼이나 EVM RPC URL이 아닙니다. 자체 조회 어댑터가 있으면 `ClairveilPrivacyReadApi`를 대신 전달합니다. |
| `PrivacyMaterial` | 선택한 계정의 프라이버시 키 묶음입니다. 다시 열 때도 같은 키가 필요합니다. 일반 지갑 주소만으로는 입금 노트를 복호화할 수 없습니다. |

Cosmos를 예로 들면 기존 월렛의 압축 공개키를 그대로 사용합니다. 아래 `signRootMessage`는 **앱의 함수**입니다. 사용자에게 용도를 알리고, 기존 월렛의 재현 가능한 서명 규칙으로 이 메시지 바이트에 서명합니다. Cosmos SignDoc에 하는 서명이나 거래 승인이 아닙니다.

```kotlin
val pub = existingWalletSigner.publicKey()
val message = ClairveilCosmosAccounts.rootSigningMessageForPublicKey(pub, cosmosConfig.accountPrefix)
val signature = signRootMessage(message)
val material = try {
    ClairveilCosmosAccounts.deriveFromRootSignature(
        pub, signature, cosmosConfig.accountPrefix, cosmosConfig.shieldedAddressPrefix, cosmosConfig.chainId
    )
} finally { signature.fill(0) }
```

체인 private key를 SDK에 넘길 필요는 없습니다. 단, **이 루트 서명도 비밀**입니다. 서명값·인코딩·메시지 바이트가 바뀌면 다른 쉴디드 주소가 나올 수 있으므로 기존 주소로 복구되는지 확인하세요. 동일 서명을 재현할 수 없는 signer라면 원래 루트를 안전하게 백업해야 합니다. 이미 호환되는 루트를 보관하는 월렛은 `RootSeed`와 `ClairveilCore.derivePrivacyMaterial`로 바로 복원할 수 있습니다. EVM은 Cosmos 주소 파생 대신 `ClairveilEvmAccounts`와 원래의 EVM 주소·공개키·서명 규칙을 사용합니다. 계정을 잠글 때 진행 중 작업을 종료한 뒤 `material.close()`를 호출하세요.

## 2. 먼저 잔액만 띄우기

```kotlin
val home = ClairveilWalletReader.open(
    restEndpoint = restEndpoint,
    network = network,
    material = material,
    notes = accountNotes,
    recovery = recovery,
    reservationIndex = accountIndex // 선택 사항. 빼면 체인 미사용액만 제공.
)
val snapshot = home.refreshBalance(asset) // suspend 함수. UI 코루틴에서 호출 가능.
```

로컬에서 처음 확인할 때는 `accountNotes = InMemoryClairveilNoteStore()`, `recovery = V2NoteCipher()`로 시작해도 됩니다. signer·Prover·회로 검증키·ABI는 필요 없습니다. 메모리 저장소는 재시작하면 커서를 잃고, JVM cipher는 개발용 구현입니다. 실제 월렛에서는 화면마다 새 저장소를 만들지 말고 같은 암호화된 계정별 저장소와 연산 백엔드를 사용하세요. ‘조회 전용’은 **서명·방송 API가 없다**는 뜻입니다. 현재 키 규격에서 조회용 공개키만으로 가능한 watch-only 월렛이라는 뜻은 아닙니다. REST 노드가 제공하는 체인 뷰를 신뢰하는 방식이며 라이트 클라이언트는 아닙니다.

| 조회 결과 | 화면에서는 |
| --- | --- |
| `!scanComplete` | 아직 스캔 중입니다. `refreshBalance(asset, maxPages = 20)`를 다시 호출하면 저장한 커서부터 이어갑니다. 한 번에 전부 돌릴 필요는 없습니다. |
| `unverifiedNoteCount > 0` | 사용 여부가 확인되지 않은 노트가 있습니다. 조회를 재시도하고 정확한 총액을 표시하지 마세요. |
| `isFullyVerified && reserved == null` | `verifiedUnspent`가 체인 기준 미사용 총액입니다. 예약 저장소를 연결하지 않았으므로 앱이 당장 사용할 수 있는 금액은 제공하지 않습니다. |
| `available != null` | 해당 `stateHeight`의 미사용액에서 로컬 예약을 뺀 가용액입니다. 이 경우에만 `0`을 확정된 가용액으로 표시할 수 있습니다. `reserved`는 수수료가 아니라 다른 작업이 잡고 있는 미사용액입니다. |

미완료 상태의 `verifiedUnspent`는 **지금까지 확인된 금액**일 뿐입니다. `available ?: 0`으로 처리하지 마세요. 한 번의 refresh는 한 블록 높이에서 노트를 찾고 nullifier를 확인합니다. 이벤트 없는 블록에서는 마지막 커서 높이가 조회 높이보다 낮아도 정상입니다. 이 결과는 거래 승인이 아닙니다. 노드에 연결할 수 없거나 체인이 다르면 예외가 발생합니다. 이전 값을 보존한다면 ‘마지막 조회값’으로 표시하세요. 일반 transparent 잔액은 기존 체인 잔액 API로 조회합니다.

복원 직후라 어느 자산을 받았는지 모를 수도 있습니다. 이때는 `home.synchronize(maxPages = ...)`를 `hasMore == false`까지 이어 호출하고 `home.knownNotes()`로 **모든 자산**의 노트를 조회하세요. 후자는 사용 여부를 다시 확인하지만 커서를 움직이지 않습니다. denom을 모르는 자산은 매핑 전까지 field ID로 남습니다. 노트 스캔 없이 네트워크 설정만 확인하려면 `home.runtime()`을 씁니다. 이들은 선택 사항이며 `refreshBalance`를 호출하기 위한 선행 단계가 아닙니다.

‘조회 전용’은 **체인에 쓰지 않는다**는 뜻입니다. 스캔 결과와 커서는 로컬 DB에 기록하고, 예약 인덱스가 연결되어 있으면 체인에서 확인된 소비와 로컬 예약도 대조합니다. 조회 전용이라도 다른 계정의 노트 파티션이나 거래 월렛과 별개인 예약 저장소를 연결하면 안 됩니다.

## 3. 거래 기능 연결하기

`ClairveilReservationIndex(durableReservationStore, persistentIndexKey)`를 만들고 조회와 거래가 같은 인덱스를 보게 합니다. 아래 구성은 화면별이 아니라 계정별로 한 번만 하면 됩니다.

```kotlin
val storage = ClairveilStorage(
    notes = accountNotes,
    reservationIndex = accountIndex,
    journal = { record -> durableJournal.open(record) }
)
val proving = ClairveilProving(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    artifacts = independentlyPinnedArtifacts,
    cryptography = reviewedSecretBackend
)
val client = ClairveilCosmosClient(cosmosConfig, existingWalletSigner)
val wallet = client.wallet(network, material, storage, proving)
val homeScreenReader: ClairveilWalletReader = wallet // 거래 월렛이 이미 있다면 reader를 또 만들 필요가 없습니다.
```

`durableJournal.open`은 **앱 DB의 함수**입니다. SDK가 넘긴 `operationId`, `payloadHash`, `action`, `expiresAtUnix`, `canRelay`를 먼저 영속 저장하고 그 행에 연결된 `PrivacySubmissionObserver`를 반환하세요. 저장에 실패하면 SDK는 서명 가능한 핸들을 반환하지 않고 입력 예약을 정리합니다. 준비 기록은 서명·방송했다는 뜻이 아닙니다. 예전처럼 observer만 받는 생성자도 남겨뒀습니다. 그 경로에서는 제출 전에 앱이 직접 준비 기록을 남겨야 합니다.

`existingWalletSigner: CosmosClairveilSigner`의 `address(prefix)`, `publicKey()`, `signDirect(signDocBytes)`를 월렛의 기존 서명기로 연결합니다. 수수료·denom·gas 설정은 [Cosmos 어댑터](COSMOS_SDK_ADAPTER_KR.md)를 참고하세요. EVM은 `ClairveilEvmClient(deployment, rpc, existingEvmSigner, reviewedV2Abi, queries).wallet(...)`이며, `EvmSigner`가 체인 ID·주소·서명된 트랜잭션 바이트를 제공합니다. 호환되는 privacy 조회 API만 쓸 때 ABI는 필요 없지만, EVM에 쓰려면 실제 V2 배포와 그에 맞는 ABI가 필요합니다.

SDK가 DB나 릴레이 서버를 제공한다는 뜻은 아닙니다.
네트워크 신뢰 기준은 조회하는 노드·Prover와 독립적으로 인증된 운영자 설정에서 받아야 합니다.
로컬 개발 번들에서는 `AuditVerifierArtifacts.load(manifestBytes, network.circuitIdentity, verificationKeysByCircuit, allowDevelopmentArtifacts = true)`로 위의 `independentlyPinnedArtifacts`를 만들고, 연산 구현으로 `JvmClairveilCryptography.forDevelopmentOnly()`를 사용합니다. 로더는 정확한 manifest와 검증키 네 개를 확인합니다. 현재 버전은 **개발용이라고 표시된 번들에 명시적으로 동의한 경우만** 받습니다. URL만 운영 주소로 바꿔 배포할 수 있다는 뜻이 아닙니다.

`ClairveilStorage`에는 DB와 별도로 보관하고 재시작 후에도 유지되는 32바이트 이상 index key가 필요합니다.
예약 owner는 지갑·네트워크·풀 범위에서 SDK가 계산합니다. Storage의 close는 자신이 복사한 키를 지울 뿐,
앱 DB나 이미 만들어진 manager를 닫지 않습니다. Wallet은 전달받은 material과 저장소의 소유권을 가져가지 않습니다.
계정·네트워크·풀별 note partition을 분리하고 소유자를 모르는 기존 inventory를 연결하면 안 됩니다.
[노트 저장소](../app/src/main/java/io/clairveil/sample/data/SqliteNoteStore.kt)와 [예약 저장소](../app/src/main/java/io/clairveil/sample/data/SqliteReservationStore.kt)에서 원자적으로 기록하는 예시를 볼 수 있습니다. DB는 남았는데 index key를 잃어버린 경우 새 키를 조용히 생성하면 기존 예약이 없는 것처럼 보일 수 있습니다. 먼저 키를 복원하거나 미해결 거래를 대조하세요.

`beforeBroadcast`에서는 서명 바이트 식별 정보와 예상 tx hash를
영속 기록하고, `accepted`에서는 접수를 기록합니다. 기록이 완료되기 전 외부 방송·다음 영수증 처리를 진행하면 안 됩니다.
운영 앱에서 저수준 `untracked` observer를 사용하면 안 됩니다.
노트 평문, 감사·Disclosure blinding, preparation과 full witness는 journal에 넣지 않습니다.

## 4. 원하는 거래 한 가지 준비하기

송금·출금을 준비하기 전에 먼저 잔액을 갱신하세요. 준비 과정에서 이미 발견한 입력의 미사용 여부는 재확인하지만 새 입금을 대신 스캔하지는 않습니다. `expiresAtUnix`는 밀리초가 아닌 **초 단위 절대 만료 시각**입니다. 예를 들어 5분 뒤라면 `System.currentTimeMillis() / 1000 + 300`입니다.

```kotlin
val deposit = wallet.prepareDeposit(asset, amount, expiresAtUnix, memo = memo)
val transfer = wallet.prepareTransferStep(payment, expiresAtUnix, disclosure = disclosureOptions)
val batch = wallet.prepareBatchTransfer(payments, expiresAtUnix, disclosures = disclosureOptionsByPayment)
val withdrawal = wallet.prepareWithdrawStep(asset, amount, transparentRecipient, expiresAtUnix, relayed = true)
```

위 호출들은 각각 독립된 예시입니다. 선택지를 보여주기 위해 같은 노트를 쓰는 여러 거래를 동시에 준비하지 않습니다.
금액은 화면용 문자열이 아닌 `BaseUnits`입니다. 송금 대상은 `TransferRecipient(shieldedAddress, asset, amount, memo)`이고, 출금할 때만 transparent 수신 주소를 전달합니다. `inventory(asset)`는 **이미 발견한 노트만** 대상으로 사용 여부를 다시 확인합니다. 이전 숫자형 `balance(asset)`도 새 입금을 찾지 않으므로 deprecated입니다. 홈 화면에는 `refreshBalance`를 사용하세요.
거래 응답만 보고 새 노트를 추가하거나 잔액을 늘리지 않습니다. 검증된 scan 결과만 노트를 추가합니다.

`synchronize`는 고정 높이 typed scan과 원자적인 checkpoint를 사용하고 페이지 중간 이벤트도 복구합니다.
`hasMore`이면 앱이 명시적으로 이어서 호출합니다. 일반 재시작·재개에 genesis 재스캔이 필요한 것은 아닙니다.
Room/SQLCipher 등은 같은 원자적 계약을 구현하면 되며 SDK가 DB 기술을 선택하지 않습니다.

## 5. 한 거래씩 승인하고 결과 갱신하기

준비 API 내부에서 검증, 입력 선택·경로 조회, 예약, 감사·출력 구성, proving과 필수 로컬 Groth16 검증을 수행합니다.
Full witness를 신뢰한 Prover로 보낼 수 있으므로 준비 호출 전 privacy 승인을 받아야 합니다.
로컬 proof 검증이 이미 전달한 비밀을 회수해주는 것은 아닙니다.

승인 화면에는 `action`, `details`, `expiresAtUnix`, 실제 수수료 부담자·수수료, 출력별 `outputDisclosure(index)`와 `hasSelfViewDisclosure(index)`를 표시합니다. 이 정보 때문에 앱이 `proof.intent`에 직접 접근할 필요는 없습니다. 특수 연동을 위한 공개 proof는 계속 제공합니다.
`details.payments`는 helper·잔돈을 포함한 실제 출력 금액·수신자를 제공합니다. 공개 transfer proof만으로는
읽을 수 없는 값입니다. Details는 민감한 로컬 승인 정보이지 공개 journal 데이터가 아니며 문자열 출력도 가립니다.

```kotlin
val anotherStep = wallet.prepareTransferStep(payment, expiresAtUnix).use { step ->
    if (!approve(step)) return@use false // 앱의 승인 UI. 거절하면 사용하지 않은 예약을 SDK가 정리합니다.
    val receipt = step.submit()
    showConfirmation(receipt.txHash) // 앱의 결과 UI
    step.requiresAnotherStep
}
val after = wallet.refreshBalance(asset)
// anotherStep이면 스캔 완료 후 다음 단계를 새로 준비하고 별도로 승인을 받습니다.
```

`use` 안에서 제출·전달하지 않고 나오면 취소나 예외가 발생해도 준비 상태를 정리합니다. 반대로 이미 제출·전달을 시도한 거래는 되돌리거나 재시도하지 않습니다. 화면 생명주기를 직접 관리한다면 `submit`·`handoff`·`discard`를 따로 쓸 수 있습니다. 프로세스 강제 종료 시에는 취소 코드도 실행될 수 없으므로 재시작 시 영속 기록과 체인을 대조해야 합니다.

- `CREATE_ZERO_NOTE`: 2x2 회로에 필요한 0-note를 만드는 유저 부담 deposit.
- `MERGE_NOTES`: 노트를 합치는 유저 부담 self-transfer.
- `PREPARE_WITHDRAW`: 정확한 출금 금액의 노트를 만드는 유저 부담 self-transfer.
- `TRANSFER`, `BATCH_TRANSFER`, `WITHDRAW`, `DEPOSIT`: 해당 최종 거래.

Helper가 확정되면 동기화한 뒤 다음 단계를 명시적으로 준비합니다. SDK가 몰래 반복 실행·자동 서명하거나
helper를 릴레이어에게 넘기지 않습니다. Batch는 입력 1..16개·출력 1..32개의 단일 proof이며 여러 일반
transfer로 대체하지 않습니다. 잔돈을 만들 출력 슬롯도 필요합니다.
회로 용량·uint128 범위에서 선택할 수 없으면 부분 실행하지 않고 재계획이 필요한 실패로 처리합니다.
32개 출력을 모두 결제에 쓰면 입력 합계가 결제 합계와 정확히 같아야 합니다. SDK는 같은 금액의 노트와
입력 조합을 찾지만, 모바일에서 지갑 전체를 무제한으로 탐색하지 않습니다. 실패하면 잔돈 칸을 남기거나
먼저 정확한 노트를 준비하세요. 사용 가능한 총액보다 큰 전송·출금은 유료 준비 거래를 만들기 전에 거절합니다.

## Relay와 복구

`relayed = true`로 준비된 최종 출금만 `canRelay = true`입니다.
`handoff()`는 신선도·미사용 상태를 재확인하고 외부 전달을 기록한 뒤 로컬 제출·취소 권한을 소모합니다.
출금 수신자는 proof에 고정된 그대로이고 릴레이어가 자신의 체인 signer와 수수료를 사용합니다.
수신자의 가스 잔액은 필요 없으며 노트를 릴레이어에게 먼저 보내는 구조가 아닙니다.

```kotlin
wallet.prepareWithdrawStep(asset, amount, recipient, expiresAtUnix, relayed = true).use { step ->
    if (!approve(step)) return@use
    if (step.canRelay) {
        relayClient.deliver(step.operationId, step.handoff()) // 앱이 정한 인증된 전달 규격.
    } else {
        step.submit() // 사용자가 수수료를 내는 준비 거래. 확정·갱신 후 다음 승인을 받습니다.
    }
}
```

`handoff()`를 하는 순간, **네트워크로 전달하기 전이라도** 기존 핸들은 소모됩니다. 전달 중 타임아웃이 나면 같은 operation ID로 릴레이어의 접수 여부와 체인 결과를 대조하세요. 새 출금을 만들어 다시 보내거나 준비 거래를 릴레이어에게 넘기면 안 됩니다.

네트워크 relay 프로토콜·인증과 서버는 앱/서비스의 책임입니다. 검증 완료 공개 객체는 임의 JSON import API가
아닙니다. 수신 서비스는 요청·proof·runtime을 독립적으로 검증해야 합니다.
신뢰하지 않는 wire 데이터를 `VerifiedAuditProof`로 역직렬화하면 안 됩니다.

Handle은 일회용입니다. 방송 전 승인 거절, 외부 접수, 결과 불확실 상태를 구분합니다.
불확실한 방송·handoff는 영속 기록과 체인 증거로 대조할 때까지 예약을 막아둡니다.
재시작이 이전 서명·proving 권한을 복원하지 않습니다. 성공 응답만으로 노트를 spent로 표시하지 않습니다.

## 어댑터와 앱 책임

Cosmos는 chain ID, prefix, denom, fee와 gas 정책을 명시적으로 구성합니다.
EVM은 신뢰한 배포 정보, chain-aware signer와 검토된 V2 ABI adapter가 추가로 필요합니다.
두 경로 모두 공통 wallet lifecycle과 검증기를 사용하며 어댑터마다 planner를 복제하지 않습니다.

일반 transparent 잔액, 범용 서명, 수수료 정책, 승인 UI, 키 보관·백업, DApp 권한은 앱이 담당합니다.

## 마이그레이션

이번 정리는 source/binary 호환성이 깨지는 변경입니다.
`ClairveilEvmWalletClient`, V1 submit/prover DTO, legacy note/Disclosure codec,
이벤트·로그 scan fallback과 개별 cursor setter를 제거했습니다.
대신 `client.wallet(...)`과 명시적인 prepared transaction을 사용합니다.

V2 note codec과 version-3 저장 row만 사용합니다. Note randomness는 과거 rho/blinding 별칭 없이
하나의 정규 필드를 사용하고, scan audit epoch도 unsigned 표현 하나만 사용합니다.
기존 DB partition과 미해결 journal은 대조를 위해 보존합니다. V1 row/cursor의 이름만 V2로 바꾸거나
미해결 예약을 삭제하고 암호문을 재해석하면 안 됩니다. 자동 자금 이전도 제공하지 않습니다.
호환 V2 체인과 인증된 새 network/artifact 신뢰 기준을 준비해야 합니다.
이전에 직접 구성한 V2 reservation manager에서 옮기는 경우에도 owner/index-key namespace를 먼저 대조해야 합니다.
기존 owner의 pending 작업이 있는데 새 파생 owner ID의 예약 목록이 비어 있다는 이유로 새 작업을 시작하면 안 됩니다.

## 범위

공개 데이터 proof 검증기는 구현했고 실제 proof로 검증했습니다.
운영용 secure-memory backend, 모바일 내장 Prover, relay 서버나 배포된 EVM V2 ABI까지 구현한 것은 아닙니다.
명시적 JVM 비밀 연산 backend는 개발용입니다. [로컬 Cosmos E2E](COSMOS_V2_LOCAL_E2E_KR.md)로
실제 노드·Prover 실행을 검증하며, 남은 기기·배포 검증 범위는 검증 문서를 참고합니다.
