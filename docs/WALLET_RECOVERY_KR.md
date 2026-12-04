# 지갑 상태 저장과 복구

[English](WALLET_RECOVERY.md) · [지갑 연동 가이드](WALLET_API_KR.md)

영수증이나 캐시의 `spent = false`만으로 노트를 다시 쓸 수 있다고 판단하지 마세요. 최신 체인 상태와 기기에 저장된 예약을 함께 확인합니다.

## 앱이 저장할 것

| 저장소 | 지켜야 할 규칙 |
| --- | --- |
| [노트와 스캔 위치](../app/src/main/java/io/clairveil/sample/data/SqliteNoteStore.kt) | 비공개 데이터는 암호화하고 계정·네트워크·풀별로 분리합니다. 노트, 미완료 스캔 데이터, 커서를 한 번에 저장하세요. |
| [예약](../app/src/main/java/io/clairveil/sample/data/SqliteReservationStore.kt) | 조회와 거래에 같은 인덱스를 쓰고, 거래의 입력을 한 번에 예약하거나 해제합니다. 최소 32바이트의 고정 비밀 인덱스 키를 DB 밖에 보관하세요. 잃어버리면 복구하거나 기존 예약을 대조한 뒤 교체합니다. |
| [제출 기록](../app/src/main/java/io/clairveil/sample/data/SampleJournal.kt) | `journal.open(record)`에서 `operationId`, `payloadHash`, `action`, `expiresAtUnix`, `canRelay`를 저장합니다. 전송 전 `beforeBroadcast`에서 서명 바이트의 지문과 예상 체인 해시를, 영수증 조회 전 `accepted`에서 노드가 반환한 해시를 기록합니다. |

작업의 `payloadHash`는 체인 거래 해시가 아닙니다. 복호화한 노트, 증명용 비공개 입력, 루트 서명, 블라인딩 값, 승인 객체는 제출 기록에 남기지 마세요.

## 앱을 다시 열었을 때

- **자산을 알고 있다면:** `refreshBalance(asset, maxPages = 20)`로 저장한 커서에서 이어서 읽습니다.
- **모든 자산을 찾으려면:** `synchronize(maxPages = 20)`를 `hasMore`가 거짓이 될 때까지 호출한 뒤 `knownNotes()`로 조회합니다. 스캔은 로컬 저장소를 갱신하며 `knownNotes()`만으로는 새 입금을 찾지 못합니다.
- **제출이나 릴레이 응답이 끊겼다면:** 원래 거래 해시나 릴레이 ID로 영수증과 노트 사용 여부를 대조합니다. 결과가 확인될 때까지 예약을 유지하고, 다시 서명하거나 보내지 마세요. 로컬 객체를 버려도 릴레이 인계는 취소되지 않습니다.
- **계정이나 네트워크가 바뀌었다면:** 진행 중인 작업을 취소하고 이전 결과를 폐기합니다. 비밀값을 닫은 뒤 해당 계정과 네트워크의 저장 공간을 여세요.

**직접 제출한** 거래의 검증된 영수증에 `directRevert`가 있으면, 원래 계정의 저장소를 써서 `reader.refreshBalance(asset).releaseRevertedInputs(reservations, operationId, directRevert)`를 호출합니다. 체인과 서명된 거래 해시가 일치하고 영수증 높이 이상에서 모든 입력이 미사용으로 확인돼야 예약이 해제됩니다. 응답이 끊기거나 대납 거래가 실패해도 이미 전달한 증명은 회수되지 않습니다.

## 이전 버전에서 넘어올 때

V1 노트·커서·미확정 제출 기록은 V2와 분리합니다. 확인된 네트워크 설정과 증명 파일로 V2 저장 공간을 새로 만드세요. 저장소를 정리하거나 예약 인덱스 키를 바꾸기 전에는 기존 제출과 예약부터 대조합니다. 기존 V2 체크포인트는 [스캔 저장소 이전](WALLET_REFRESH_KR.md#기존-스캔-저장소-이전)을 참고하세요.

[조회·저장 요건](V2_RUNTIME_AND_SCAN_KR.md) · [거래 처리 순서](V2_TRANSACTIONS_KR.md)
