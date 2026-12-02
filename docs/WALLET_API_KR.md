# 지갑 연동 가이드

[English](WALLET_API.md) · [SDK 설치](DISTRIBUTION_AND_R8_KR.md) · [샘플 연동 코드](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt)

잔액 화면부터 붙인 뒤, 거래가 필요할 때 증명과 서명을 연결하세요. 아래 코드는 **잠금을 해제한 계정 하나**를 대상으로 코루틴에서 실행합니다. `signRootMessage`, `journal`, `reviewBeforeSigning`, `relay`는 SDK가 제공하는 서비스가 아니라 앱이 연결할 부분입니다.

## 1. 같은 보호 계정 열기

공개 주소만으로는 노트(비공개 결제 기록)를 복호화할 수 없습니다. 기존 보호 계정의 루트 비밀값을 열거나, 기존 계정 서명기로부터 파생합니다. Cosmos 지갑의 예입니다.

```kotlin
val pub = signer.publicKey()
val message = ClairveilCosmosAccounts.rootSigningMessageForPublicKey(pub, config.accountPrefix)
val signature = signRootMessage(message)
val material = try {
    ClairveilCosmosAccounts.deriveFromRootSignature(
        pub, signature, config.accountPrefix, config.shieldedAddressPrefix, config.chainId
    )
} finally {
    signature.fill(0)
}
```

`signRootMessage`는 정확히 이 바이트에 지갑이 원래 사용한 방식으로 서명해야 합니다. **거래 승인 서명이 아닙니다.** 이 서명 자체가 비밀이므로 로그에 남기지 마세요. 같은 서명을 재현할 수 없는 지갑은 원래 루트를 안전하게 백업하고, 복구 후 보호 주소가 이전과 같은지 확인하세요. EVM 지갑을 처음 만들 때 원문 바이트의 Keccak-256 해시에 서명했다면, 압축 공개키와 65바이트 서명으로 `ClairveilEvmAccounts.deriveFromRecoverableRootSignature()`를 호출합니다. personal-sign 서명은 사용할 수 없습니다. 기존에 압축 서명 방식으로 만든 지갑은 `deriveFromRootSignature()`를 유지하세요. 방식을 바꾸면 다른 보호 주소가 만들어집니다. 지갑을 잠글 때는 `material`을 닫습니다.

## 2. 잔액 표시하기

| 한 번 연결할 값 | 어디에서 가져오나요? |
| --- | --- |
| `restEndpoint`, `network`, `canonicalDenom` | 지갑의 네트워크 설정. EVM RPC가 아닌 프라이버시 REST 주소를 씁니다. 체인 ID, 네트워크 nonce, 시작 높이, 회로 식별값은 조회 중인 노드가 아닌 별도로 확인한 배포 정보에서 가져옵니다. |
| `notes`, `recovery` | 계정별 암호화 노트 저장소와 노트 복호화 구현. 일회성 로컬 조회에는 `InMemoryClairveilNoteStore()`와 `V2NoteCipher()`를 쓸 수 있습니다. |
| `index` | 거래에 사용할 것과 동일한 `ClairveilReservationIndex`. 사용 가능 잔액이 필요 없을 때만 생략합니다. |

```kotlin
val asset = AssetId(canonicalDenom)
val reader = ClairveilWalletReader.open(restEndpoint, network, material, notes, recovery, index)
val snapshot = reader.refreshBalance(asset, maxPages = 20)
```

| 결과 | 화면에 표시할 값 |
| --- | --- |
| `!snapshot.scanComplete` | 스캔 중. 다시 호출하면 저장한 위치부터 이어갑니다. |
| `snapshot.unverifiedNoteCount > 0` | 사용 여부를 아직 모르는 노트가 있습니다. 확인된 금액은 최솟값입니다. |
| 검증 완료, 예약 인덱스 없음 | `verifiedUnspent`는 체인에서 확인한 미사용 합계이지 지금 쓸 수 있는 합계는 아닙니다. |
| `snapshot.available != null` | `stateHeight` 시점에 예약분을 뺀 사용 가능 잔액입니다. **값이 실제로 0일 때만 0으로 표시하세요.** |

연결 실패나 다른 체인에 접속한 경우는 오류입니다. 이전 잔액을 유지한다면 최신 값이 아님을 표시하세요. 공개 잔액은 기존 체인 API로 따로 조회합니다. 보호 잔액을 읽는 데 서명기·증명 서버·ABI는 필요 없습니다. [전체 자산 복구와 저장 방식](WALLET_RECOVERY_KR.md)

`snapshot.availableNotes`가 null이 아니면 같은 높이에서 미사용이 확인됐고 예약되지 않은 노트만 들어 있습니다. 이 노트의 금액을 `ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal)`에 전달해 준비 거래를 미리 표시할 수 있습니다. 미리보기는 노트를 예약하거나 서명·전송하지 않습니다.

## 3. 기존 서명기와 증명 서버 연결하기

```kotlin
val storage = ClairveilStorage(notes, index) { record -> journal.open(record) }
val proving = ClairveilProving(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    artifacts = pinnedArtifacts,
    cryptography = secretBackend
)
val wallet = ClairveilCosmosClient(config, signer).wallet(network, material, storage, proving)
```

[Cosmos 서명기](COSMOS_SDK_ADAPTER_KR.md) 또는 [EVM 서명기와 배포 ABI](EVM_PRECOMPILE_KR.md)를 연결하면 동일한 `ClairveilWallet`을 얻습니다. 이 객체로 잔액도 읽을 수 있습니다. 수수료와 가스는 앱 정책입니다. 앱의 거래 기록 저장소는 관찰 객체를 반환하기 **전에** 해당 작업을 디스크에 기록해야 합니다.

로컬 테스트에서는 배포와 일치하는 manifest와 검증키 네 개를 `AuditVerifierArtifacts.load(..., allowDevelopmentArtifacts = true)`로 읽고 `JvmClairveilCryptography.forDevelopmentOnly()`를 사용합니다. 현재 로더는 개발용 파일을 명시적으로 허용한 경우만 받습니다. 증명 서버 URL만 바꿔 운영용으로 쓸 수는 없습니다. [증명 서버와 파일 검증](V2_PROVER_KR.md)

## 4. 거래 한 건 승인하기

보호 잔액을 쓰려면 먼저 스캔을 마치고 사용 가능 잔액을 확인하세요. **준비 메서드를 호출하기 전에 동의를 받아야 합니다.** 이때 비공개 입력이 증명 서버로 전송되므로 나중에 서명을 취소해도 전송을 되돌릴 수 없습니다. 금액은 정수 최소 단위, 만료 시간은 초 단위 Unix 시각입니다.

```kotlin
val payment = TransferRecipient(shieldedRecipient, asset, BaseUnits.of(10))
val expiresAtUnix = System.currentTimeMillis() / 1000 + 300
val needsAnotherStep = wallet.prepareTransferStep(payment, expiresAtUnix).use { step ->
    if (!reviewBeforeSigning(step)) return@use false
    val result = step.submit()
    showTransaction(result.txHash)
    step.requiresAnotherStep
}
val after = wallet.refreshBalance(asset)
```

승인 화면에는 실제 동작, 수수료 부담자와 금액, 받는 주소, 송금액, 잔돈, 만료 시각, 출력별 공개 설정을 표시하세요. 거절하면 `use`가 미사용 거래를 폐기합니다. `needsAnotherStep`이 참이면 스캔을 마친 뒤 **다음 거래를 별도로 승인**받습니다. 거래가 성공했다는 영수증만으로 노트 잔액이 증가하지 않습니다.

| 사용자 동작 | 호출 | 주의할 점 |
| --- | --- | --- |
| 입금 | `prepareDeposit(asset, amount, expiresAtUnix)` | 자금을 내는 서명 계정이 원금을 부담합니다. |
| 보호 송금 | `prepareTransferStep(payment, expiresAtUnix)` | 보호 주소로 보냅니다. 0원 노트 생성이나 노트 합치기가 먼저 필요할 수 있습니다. |
| 일괄 송금 | `prepareBatchTransfer(payments, expiresAtUnix)` | 같은 자산을 증명 하나로 처리합니다. 입력 16개, **잔돈 포함** 출력 32개까지이며 자동 분할하지 않습니다. |
| 출금 | `prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix)` | 받는 주소는 공개 주소입니다. 출금액에 딱 맞는 노트를 만들기 위한 거래는 사용자가 부담합니다. |

## 5. 최종 출금만 대납하기

```kotlin
wallet.prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix, relayed = true).use { step ->
    if (!reviewBeforeSigning(step)) return@use
    if (step.canRelay) relay.deliver(step.operationId, step.handoff()) else step.submit()
}
```

`relay.deliver`는 앱이 연결한 인증된 릴레이 서비스입니다. 준비 거래는 사용자가 서명하고 수수료도 직접 냅니다. 릴레이어는 **마지막 출금만** 서명하고 수수료를 냅니다. 노트를 릴레이어에게 보내는 것이 아닙니다. `handoff()` 후 응답이 끊겨도 서명 권한이 돌아오는 건 아니므로 같은 작업 ID로 결과를 확인하세요. [저장·응답 유실·마이그레이션](WALLET_RECOVERY_KR.md)

릴레이가 `audit-withdraw-v2` JSON을 받는다면 **인계 전에** 승인된 이벤트, 수수료 납부자, 호출 데이터 해시, 재조회할 릴레이 요청 ID를 저장합니다. 사용자 승인 후 `AuditWithdrawV2Artifact.encode(step.handoff(), asset, accountPrefix)`로 만든 바이트만 앱의 인증된 릴레이 연결로 보내고, 사용한 버퍼는 지우세요. 응답이 끊기면 저장한 요청 ID로 조회합니다. 노트·지출 키·증명용 비공개 입력은 릴레이어에게 보내지 않습니다.
