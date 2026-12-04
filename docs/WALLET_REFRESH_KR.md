# 보호 잔액 갱신과 거래 복구

[English](WALLET_REFRESH.md) · [지갑 연결](WALLET_API_KR.md)

이 예제는 Android SDK `0.2.0` 기준입니다. JitPack 빌드가 제공되기 전에는 [현재 소스에서 설치](DISTRIBUTION_AND_R8_KR.md#소스에서-설치하기)해 실행할 수 있습니다. Android `0.1.0`에는 `prepareAfterHelper`, `ScopedNoteRecordCodec`, `VersionedPrivacyScanStore`가 없습니다.

## 잔액 조회와 금액 입력

잠금을 해제한 계정·자산의 마지막 `available`을 먼저 표시하고 백그라운드에서 갱신합니다. 조회되지 않은 잔액은 0원이 아닙니다. 스캔을 마치지 못했다면 저장한 커서부터 이어갑니다. 캐시된 노트 금액과 `ClairveilPlanner.previewPreparation`으로 준비 횟수를 미리 보여 줄 수 있지만, 그 값으로 지출을 승인하지는 않습니다. 입금에는 보호 노트 조회가 필요하지 않습니다.

잔액 화면과 거래 화면에서 노트 저장소와 예약 인덱스를 공유하세요. 암호화된 v3 행을 읽고 쓸 때는 잠금이 풀린 파티션마다 `ScopedNoteRecordCodec(scope)` 하나를 두고 `codec::decode`와 `codec::encode`를 사용합니다. 재사용하는 건 검증한 노트 원본뿐이며 소비 여부·예약·경로는 다시 확인합니다. 파티션은 패스키 이름이 아니라 네트워크·풀·포맷·보호 계정으로 구분합니다. 계정이 바뀌거나 잠기면 이전 요청의 결과를 무효화하고 작업을 취소한 뒤 코덱과 키 자료를 닫으세요.

## 한 번에 한 거래만 승인하기

아래는 공개 주소로 출금하는 예입니다. 송금은 두 곳의 `prepareWithdrawStep`을 승인한 수신자·금액·공개 범위의 `prepareTransferStep`으로 바꾸면 됩니다. 첫 증명 요청 전에는 비공개 입력 전송에 동의를 받고, **매번 서명하기 전에** 동작·금액·수신자·수수료 부담자·수수료·만료 시각을 확인하세요. 예제의 저널·릴레이·화면 함수는 앱이 구현합니다.

```kotlin
var parentId: String? = null
var step = wallet.prepareWithdrawStep(asset, amount, recipient, expiry, relayed = relayFinal)
while (true) {
    val previous = step
    val continueAfterHelper = previous.use { approved ->
        if (!reviewBeforeSigning(approved)) return@use false
        // 제출 전에 원래 요청, 부모 작업, 순서가 보존된 준비 거래 효과를 영속 저장합니다.
        val recovery = approved.helperEffects?.let(ClairveilHelperEffectsCodec::encode)
        journal.saveApproved(parentId, approved.operationId, intent, expectedEvent(approved), recovery)
        if (approved.canRelay) {
            val id = journal.saveRelayIntent(approved.operationId, payer, expectedEvent(approved), callDigest(approved))
            val bytes = AuditWithdrawV2Artifact.encode(approved.handoff(), asset, accountPrefix)
            try { relay.deliver(id, bytes) } finally { bytes.fill(0) }
            return@use false // 인계는 거래 성공 영수증이 아닙니다.
        }
        // 제출 관찰자는 beforeBroadcast에서 서명된 거래의 예상 해시를 먼저 저장합니다.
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

코덱은 암호화 기능이 아닙니다. 반환된 바이트는 지갑의 암호화·인증된 저널에 저장하세요. 재시작하면 `ClairveilHelperEffectsCodec.decode(bytes)`로 복원하고 `ClairveilHelperEffectsCodec.requireAction(effects, savedAction)`으로 저장된 동작과 대조합니다. 기록을 읽지 못해도 거래를 다시 제출하지 마세요.

`saveRelayIntent`는 같은 요청에 **같은 ID**를 저장하고 반환해야 합니다. 릴레이 제출과 상태 조회에 이 ID를 사용합니다. 위 인코딩은 릴레이가 `audit-withdraw-v2`를 받을 때만 사용하세요. 준비 거래는 사용자가 부담하고 최종 출금만 대납할 수 있습니다.

SDK 어댑터가 성공 영수증을 반환했다는 건 예상한 거래가 블록에 포함돼 실행됐다는 뜻입니다. 최종 완료 표시는 해당 네트워크의 확정 기준에 따르고, 내역은 별도로 갱신하세요. 콜백은 원래 입력이 소비되고 0원 노트를 포함한 내 출력이 사용 가능한지 확인한 뒤 실행됩니다. 바깥의 지갑이 아니라 콜백의 지갑으로 다음 단계를 준비하며 자동 서명하지 않습니다. 블록별 조회와 복구용 암호문이 있으면 지갑 전체를 스캔하지 않아도 되지만, 이전 저널이거나 두 번째 입력 후보가 없으면 스캔이 필요할 수 있습니다.

## 중단 후 이어가기

검증된 영수증이 내 노트에 반영됐는지는 `ClairveilReceiptProjection.walletView(snapshot).isReflected(scope to asset, receiptHeight, spentInputs, ownedOutputs)`로 확인합니다. 내 출력은 제출 전에 `step.ownedOutputCommitments(shieldedAddress)`로 구하세요. 다른 기기가 그 출력을 이미 썼어도 원래 거래는 반영된 것입니다. 다음 단계에 쓸 수 있는지는 `prepareAfterHelper`가 별도로 확인합니다.

1. 다음 단계의 방송 시도나 릴레이 인계가 이미 기록됐다면 **그 단계부터** 원래 해시나 릴레이 ID로 조회합니다. 응답이 없다는 이유로 다시 서명하지 마세요.
2. 그렇지 않으면 **같은 인증된 거래 기록**에서 부모의 효과와 서명된 거래의 예상 해시를 읽습니다. 원래 요청과 실행 결과가 일치하는지 별도로 검증하세요. EVM은 성공 영수증·계약·이벤트를, Cosmos는 블록에 포함된 거래·성공 코드·예상 메시지와 이벤트를 확인합니다. 화면의 해시와 높이만으로 성공 영수증을 만들면 안 됩니다.
3. 원래 계정에서 `wallet.prepareAfterHelper(effects, expectedTxHash, verifiedReceipt) { prepareWithdrawStep(...) }`를 호출합니다. 승인한 요청값과 콜백의 지갑을 사용하고, 반환된 단계는 부모 ID를 기록한 뒤 다시 승인받습니다. `null`이나 조회 실패는 이전 거래를 다시 내라는 뜻이 아닙니다. 반영 확인만 횟수를 제한해 재시도하고, 다른 기기에서 먼저 쓴 노트라면 원래 거래 기록과 대조하세요.

## 기존 스캔 저장소 이전

`VersionedPrivacyScanStore`는 저장 버전, 커서(미완료 이벤트 포함), 관측 높이, 블록 식별자와 노트를 한 트랜잭션으로 저장합니다. 쓸 때는 버전과 커서를 모두 비교하고, 노트 상태를 쓰거나 롤백할 때마다 버전을 올립니다.

- `STORAGE_MIGRATION_REQUIRED`: 기존 커서에는 블록 식별자가 없는데 노드가 이제 식별자를 제공합니다. **현재 블록 해시를 기존 커서에 붙이지 마세요.** 독립적으로 검증한 체크포인트부터 별도 파티션에 복구하고, 그런 지점이 없을 때만 제네시스부터 스캔합니다. 원본 버전이 그대로일 때만 교체하며 예약·미확정 제출 기록은 유지합니다.
- `QUERY_UNAVAILABLE`: 필요한 블록을 조회할 수 없습니다. 기다리거나 과거 상태를 제공하는 신뢰한 노드를 사용하세요. 커서를 지우지 않습니다.
- `INVALID_CURSOR`: 블록 해시가 충돌합니다. 해당 상태로 지출하지 말고 검증한 이전 블록부터 복구하세요. 노드 지연이나 타임아웃은 체인 분기의 증거가 아닙니다.

한 기기의 예약은 다른 기기의 소비를 막지 못합니다. 제출 직전에도 다시 확인하고, 어느 거래가 성공했는지는 체인 결과로 판단합니다. [저장과 복구](WALLET_RECOVERY_KR.md)
