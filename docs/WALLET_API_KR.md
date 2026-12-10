# 지갑 연동 가이드

[English](WALLET_API.md) · [SDK 설치](DISTRIBUTION_AND_R8_KR.md) · [샘플 연동 코드](../app/src/main/java/io/clairveil/sample/wallet/SampleSession.kt)

아래 코드는 잠금을 해제한 계정 하나를 대상으로 코루틴에서 실행합니다. `signRootMessage`, `journal`, `reviewBeforeSigning`은 앱이 구현합니다.

## 1. 같은 보호 계정 열기

기존 보호 계정의 루트 비밀값을 열거나 계정 서명기로 다시 파생합니다. Cosmos 지갑의 예입니다.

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

거래 승인 서명과 달리, 이 바이트 그대로 지갑이 원래 쓰던 방식으로 서명합니다. 루트와 서명은 로그에 남기지 마세요. 같은 서명을 재현할 수 없다면 원래 루트를 안전하게 백업하고, 복구한 보호 주소가 이전과 같은지 확인하세요. 지갑을 잠글 때는 `material`을 닫습니다.

EVM에서 원문의 Keccak-256 해시에 서명했다면 압축 공개키와 65바이트 서명으로 `ClairveilEvmAccounts.deriveFromRecoverableRootSignature()`를 호출합니다. personal-sign 서명은 사용하지 마세요. 기존 압축 서명 지갑은 `deriveFromRootSignature()`를 유지합니다. 방식을 바꾸면 다른 계정이 됩니다.

## 2. 잔액 표시하기

| 한 번 연결할 값 | 어디에서 가져오나요? |
| --- | --- |
| `restEndpoint`, `network`, `canonicalDenom` | 프라이버시 REST 주소(EVM RPC 아님), 네트워크, 자산. 체인 ID, nonce, 시작 높이, 회로 식별값은 별도로 확인한 배포 정보에서 가져옵니다. |
| `notes`, `recovery` | 계정별 암호화 저장소와 노트 복호화 구현. 로컬 테스트에는 `InMemoryClairveilNoteStore()`와 `V2NoteCipher()`를 쓸 수 있습니다. |
| `index` | 거래에도 같은 `ClairveilReservationIndex`를 씁니다. 체인에서 확인한 합계만 필요하면 생략할 수 있습니다. |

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

새로고침에 실패하면 이전 잔액이 최신 값이 아님을 표시하세요. 잔액 조회에는 서명기나 증명 서버가 필요 없습니다. [전체 자산 복구 방법](WALLET_RECOVERY_KR.md#앱을-다시-열었을-때)

필요한 준비 거래를 모두 보려면 `snapshot.availableNotes`의 금액을 `ClairveilPlanner.previewPreparation(amounts, target, forWithdrawal)`에 넘기세요. 앱에서 단계 수를 제한할 때만 `maxSteps`를 지정하세요. 마지막 입력 선택도 한 단계로 셉니다. 미리보기는 지출 승인이 아닙니다.

## 3. 기존 서명기와 증명기 연결하기

```kotlin
val storage = ClairveilStorage(notes, index) { record -> journal.open(record) }
val proving = ClairveilProving(
    prover = HttpAuditFieldProver(trustedProverOrigin),
    artifacts = pinnedArtifacts,
    cryptography = secretBackend
)
val wallet = ClairveilCosmosClient(config, signer).wallet(network, material, storage, proving)
```

[Cosmos 서명기](COSMOS_SDK_ADAPTER_KR.md) 또는 [EVM 서명기와 배포 ABI](EVM_PRECOMPILE_KR.md)를 연결합니다. 관찰 객체를 반환하기 전에 [제출 기록](WALLET_RECOVERY_KR.md#앱이-저장할-것)을 저장하세요.

위 예제는 신뢰할 수 있는 원격 증명 서버를 사용합니다. 비공개 입력을 기기 밖으로 보내지 않으려면 `ClairveilProving`에 `OnDeviceAuditFieldProver`와 그에 맞춰 고정한 파일 정보를 전달하세요. [일괄 송금만 활성화하는 예제](V2_PROVER_KR.md#기기에서-증명하기)를 참고하세요. 앱에서는 `artifacts.enabledCircuits`에 맞춰 거래 기능을 표시합니다. 일반 송금에는 송금 외에 입금 회로가 필요할 수 있고, 출금액과 일치하는 노트가 없으면 송금·입금 회로로 준비 거래를 만들 수 있습니다. 필요한 회로가 없을 때 원격 증명으로 바꾸거나 다른 거래를 대신 만들지 않습니다.

로컬 테스트에서는 `JvmClairveilCryptography.forDevelopmentOnly()`를 사용하고, 개발용 manifest와 검증키를 읽을 때 명시적으로 허용하세요. [증명과 파일 검증](V2_PROVER_KR.md)

## 4. 거래 한 건 승인하기

원격 증명 서버를 쓴다면 거래 준비 전에 그 서버로 비공개 입력을 보내는 데 동의받으세요. 금액은 정수 최소 단위, 만료 시각은 초 단위 Unix 시각입니다.

```kotlin
wallet.prepareDeposit(asset, amount, expiresAtUnix).use { step ->
    if (!reviewBeforeSigning(step)) return@use
    val included = step.submit()
    journal.saveIncluded(step.operationId, included)
}
```

서명 전에는 동작, 수신자, 금액, 수수료 부담자, 수수료, 잔돈, 만료 시각, 공개 범위를 확인하세요. 블록에 거래가 포함되면 잔액을 별도로 새로고침합니다.

| 사용자 동작 | 호출 | 주의할 점 |
| --- | --- | --- |
| 입금 | `prepareDeposit(asset, amount, expiresAtUnix)` | 자금을 내는 서명 계정이 원금을 부담합니다. |
| 보호 송금 | `prepareTransferStep(payment, expiresAtUnix)` | 보호 주소로 보냅니다. 0원 노트 생성이나 노트 합치기가 먼저 필요할 수 있습니다. |
| 일괄 송금 | `prepareBatchTransfer(payments, expiresAtUnix)` | 한 자산의 입력 16개, **잔돈 포함** 출력 32개까지 처리합니다. 자동으로 나누지 않습니다. |
| 출금 | `prepareWithdrawStep(asset, amount, publicRecipient, expiresAtUnix)` | 받는 주소는 공개 주소입니다. 출금액에 딱 맞는 노트를 만들기 위한 거래는 사용자가 부담합니다. |

## 5. 최종 출금만 대납하기

준비 거래는 사용자가 부담하고, 마지막 출금만 인증된 릴레이로 대납할 수 있습니다. `handoff()`를 호출하기 전에 [단계별 승인과 릴레이 예제](WALLET_REFRESH_KR.md#한-번에-한-거래만-승인하기)를 참고하세요.
