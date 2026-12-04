# 보호 잔액 갱신과 거래 복구

[English](WALLET_REFRESH.md) · [지갑 연결](WALLET_API_KR.md)

## 잔액 조회와 금액 입력

[잔액과 미리보기 예제](WALLET_API_KR.md#2-잔액-표시하기)를 참고하세요. 암호화된 v3 저장소에서는 네트워크·풀·포맷·보호 계정별로 잠금이 풀려 있는 동안 `ScopedNoteRecordCodec(scope)`을 재사용합니다. `codec::decode`와 `codec::encode`를 사용하고 잠글 때 코덱을 닫으세요. 캐시에 있는 노트만으로는 지금 쓸 수 있는지 판단할 수 없습니다.

## 한 번에 한 거래만 승인하기

첫 증명 요청 전에 비공개 입력 전송에 동의를 받고, 서명할 때마다 해당 거래를 확인하세요. 송금은 두 곳의 `prepareWithdrawStep`을 `prepareTransferStep`으로 바꾸고, 승인받은 결제 정보와 공개 옵션을 그대로 넘깁니다. 저널·릴레이·승인 화면은 앱이 구현합니다.

```kotlin
var parentId: String? = null
var step = wallet.prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
while (true) {
    val previous = step
    val continueAfterHelper = previous.use { approved ->
        if (!reviewBeforeSigning(approved)) return@use false
        // 제출 전에 원래 요청, 부모 작업, 준비 거래 효과를 저장합니다.
        val recovery = approved.helperEffects?.let(ClairveilHelperEffectsCodec::encode)
        journal.saveApproved(parentId, approved.operationId, intent, expectedEvent(approved), recovery)
        if (approved.canRelay) {
            val id = journal.saveRelayIntent(approved.operationId, payer, expectedEvent(approved), callDigest(approved))
            val bytes = AuditWithdrawV2Artifact.encode(approved.handoff(), asset, accountPrefix)
            try { relay.deliver(id, bytes) } finally { bytes.fill(0) }
            return@use false // 인계는 거래 성공 영수증이 아닙니다.
        }
        // beforeBroadcast에서 서명된 거래의 예상 해시를 기록합니다.
        val included = approved.submit()
        journal.saveIncluded(approved.operationId, included)
        approved.requiresAnotherStep
    }
    if (!continueAfterHelper) return
    parentId = previous.operationId
    step = wallet.prepareAfterHelper(previous) {
        prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
    } ?: return showPending(previous.operationId)
}
```

준비 거래 효과는 암호화·인증된 저널에 저장하세요. `handoff()` 전에 예상 이벤트, 수수료 부담자, 호출 데이터 해시, 고정 릴레이 ID를 기록하고 제출과 조회에 같은 ID를 씁니다. 위 예제는 `audit-withdraw-v2`를 받는 인증된 릴레이를 사용합니다. 인계하거나 응답이 끊겨도 서명 권한은 돌아오지 않습니다.

`prepareAfterHelper`는 원래 입력이 소비되고, 0원 노트를 포함한 내 출력이 사용 가능한지 확인한 뒤 콜백을 실행합니다. 콜백이 받은 지갑으로 다음 거래를 준비합니다. 자동으로 서명되지는 않습니다. 블록에 포함된 거래의 최종 완료 표시는 해당 네트워크의 확정 기준을 따르세요.

## 중단 후 이어가기

1. 다음 거래의 제출을 시도했거나 릴레이에 넘겼다면 원래 해시나 릴레이 ID로 조회합니다. 다시 서명하거나 전송하지 마세요.
2. 그렇지 않으면 부모 작업의 효과와 서명된 거래의 예상 해시를 **같은 인증된 거래 기록**에서 읽습니다. `ClairveilHelperEffectsCodec.decode(bytes)`로 복원하고 `ClairveilHelperEffectsCodec.requireAction(effects, savedAction)`으로 동작을 대조하세요. EVM에서는 성공 영수증·계약·이벤트를, Cosmos에서는 포함된 거래·성공 코드·메시지와 이벤트를 확인합니다. 해시와 높이만으로는 영수증을 검증할 수 없습니다.
3. 잠금을 해제한 원래 계정에서 승인받은 값으로 `wallet.prepareAfterHelper(effects, expectedTxHash, verifiedReceipt) { prepareWithdrawStep(...) }`를 호출합니다. 다음 거래에는 부모 ID를 기록하고 별도로 승인받습니다. `null`이나 조회 실패 시 제출이 아닌 조회만 제한적으로 재시도하세요. 다른 기기가 출력을 이미 썼다면 원래 거래를 체인 결과와 대조합니다.

`ClairveilReceiptProjection.walletView(snapshot).isReflected(scope to asset, receiptHeight, spentInputs, ownedOutputs)`로 검증된 영수증이 반영됐는지 확인합니다. 제출 전에 `step.ownedOutputCommitments(shieldedAddress)`로 내 출력을 구하세요. 다른 기기가 출력을 썼다면 기존 거래가 반영됐어도 다음 거래에는 쓸 수 없습니다.

## 기존 스캔 저장소 이전

`VersionedPrivacyScanStore`는 노트, 커서(미완료 이벤트 포함), 관측 높이, 블록 식별자, 저장 버전을 함께 저장합니다. 쓸 때는 커서와 버전을 비교하고 노트 상태를 쓰거나 롤백할 때는 버전을 올립니다.

- `STORAGE_MIGRATION_REQUIRED`: 새 블록 해시를 기존 커서에 붙이지 마세요. 별도 파티션에서 검증한 체크포인트부터, 없으면 제네시스부터 복구합니다. 원본 버전이 그대로일 때만 교체하고 예약과 미확정 제출 기록은 유지하세요.
- `QUERY_UNAVAILABLE`: 기다리거나 필요한 과거 상태를 제공하는 신뢰할 노드를 사용합니다. 커서를 지우지 마세요.
- `INVALID_CURSOR`: 블록 해시가 충돌한 상태로 지출하지 말고 검증한 이전 블록부터 복구하세요.

예약은 해당 기기에만 적용됩니다. 제출 전에 입력을 다시 확인하고, 여러 기기에서 지출이 겹치면 체인 결과로 판단하세요. [저장과 복구](WALLET_RECOVERY_KR.md)
