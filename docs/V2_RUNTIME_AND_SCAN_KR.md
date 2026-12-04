# 지갑이 내 노트를 찾는 과정

[English](V2_RUNTIME_AND_SCAN.md) · [지갑 연동](WALLET_API_KR.md) · [저장과 복구](WALLET_RECOVERY_KR.md)

`refreshBalance(asset)`는 저장한 스캔 커서부터 읽고 같은 확정 높이에서 널리파이어(노트 소비 표식)를
확인합니다. 스캔과 미사용 확인이 끝나고 계정의 예약 인덱스가 있을 때만 `available`을 반환합니다.
Cosmos와 EVM 모두 조회에는 서명기나 증명 서버가 필요 없습니다.

## 신뢰할 런타임

`V2RuntimeTrust`에는 별도로 인증한 체인 ID, 제네시스 논스, 시작 높이와 회로 식별값을 넣습니다.
검증하려는 응답 자체를 신뢰 기준으로 삼지 마세요. `ClairveilV2RuntimeLoader`는 체인 ID를 먼저
대조한 뒤 다음 항목을 조회합니다.

| 요청 | 규칙 |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | 확정된 `state_height` 선택 |
| `GET /clairveil/privacy/v2/audit/key_schedule` | 같은 높이 |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | 같은 높이의 활성 epoch |
| `circuit_config` / `disclosure_config` | 신뢰하는 회로와 V2 규격 대조 |

HTTP 어댑터는 조회를 같은 확정 블록에 고정하고, 그 블록을 다시 확인한 뒤 결과를 캐시합니다.
아직 고정한 블록이 없고 노드가 블록 식별자를 제공하지 않으면 회로·공개 설정은 최신값을, 감사
정보는 감사 설정 높이에서 읽습니다. 이 결과는 캐시하지 않습니다. 블록을 고정한 뒤 식별자를
조회할 수 없으면 `QUERY_UNAVAILABLE`, 해시가 충돌하면 `INVALID_CURSOR`입니다. 두 경우 모두
최신값으로 대체하지 않습니다.

높이를 고정할 때는 `x-cosmos-block-height`를 보냅니다. 응답의 이 헤더 또는
`grpc-metadata-x-cosmos-block-height`에 같은 높이가 있어야 하고 값이 여러 개면 모두 일치해야
합니다. 게이트웨이는 헤더를 전달해야 하며, 자체 전송 구현도 최신값으로 대체하면 안 됩니다.
스캔과 널리파이어 응답 본문에는 `state_height`가 없습니다.

키 레코드는 정확히 261바이트입니다. 합의 식별값, 키 ID, 부분군, 저장 접두사, 에포크, 활성화 높이,
출처와 Schnorr 소유 증명을 검사합니다. 에포크는 `BigInteger`로 uint64 전체를 지원하고, 높이와
스캔 시퀀스는 음수가 아닌 signed `Long` 범위여야 합니다. 소유 증명은 거버넌스 승인이나 체인
포함 증명이 아닙니다. SDK는 라이트 클라이언트·저장 증명을 검증하지 않으므로 신뢰할 노드를 사용하세요.

`schedule.halted`는 새 소비를 막지만 읽기 복구는 막지 않습니다. `manifestAvailable`은 진단값으로,
별도로 검증한 로컬 검증키의 사용 조건이 아닙니다. 과거 스캔 키는 현재 활성 에포크의 키와 달라도 됩니다.

`CommitmentPathsAtRoot`의 `snapshotHeight`는 루트 생성 높이입니다. 지갑은 0을 보내 노드가 해당
높이를 찾도록 하고, 별도 `stateHeight`로 조회 높이를 고정합니다. 자체 어댑터는
`null`이 가능한 `stateHeight`를 받고, 빈 블록이 지나도 바뀌지 않은 루트를 거부하면 안 됩니다.

## 연동

```kotlin
val wallet = client.wallet(network, material, storage, proving)
var progress = wallet.synchronize(maxPages = 20)
while (progress.hasMore) progress = wallet.synchronize(maxPages = 20)
val inventory = wallet.inventory(asset)
```

읽기 전용 연동은 `ClairveilV2Reader`를 직접 사용할 수 있습니다. V1 저장 영역은 재사용하지 마세요.

## 스캔과 저장

- `POST /clairveil/privacy/v1/privacy_scan`에 `AUDIT_V2`를 지정합니다. 경로와 페이로드의 버전은
  별개이며, V1이나 이벤트 로그 조회로 대체하지 않습니다.
- 이벤트의 모든 출력이 도착한 뒤 노트를 반영합니다. 중간 요약, 출력, 배치의 본인 열람 상태를
  커서와 함께 저장합니다. 복원한 조각은 해당 커서와 일치해야 합니다.
- 복호화는 체인 포함 증명이 아닙니다. 노트 복구는 소유자, 커밋먼트, 자산 필드와 출력 순번에 묶인
  뷰 태그를 확인합니다. 모르는 자산은 필드 식별자로 남기고, 단위를 알아내도 커밋먼트는 바꾸지 않습니다.
- 빈 스캔에서도 같은 높이에서 모든 널리파이어를 확인합니다. 불리언 `used: false`만
  `VERIFIED_UNSPENT`입니다. 응답 누락·중복·형식 오류·조회 실패 시 잔액은 미확인 상태입니다.
  이미 소비한 노트는 다시 쓸 수 없고, 조회 취소는 상위 호출에 전달합니다.
- 노트, 상태, 소비 증거, 커서, 검증 스냅샷과 정확한 V2 범위를 함께 저장하세요. 같은 트랜잭션에서
  예상 커서를, 리비전 저장소라면 리비전도 대조해야 합니다. 실패 시 기존 상태는 그대로여야 합니다.
- `inventory`는 커서를 옮기지 않고 이미 아는 노트를 확인합니다. 스캔으로 변경 사항을 저장하고,
  손상이나 체인 재구성은 검증한 체크포인트에서 복구하세요. [체크포인트 버전과 이전](WALLET_REFRESH_KR.md),
  [저장 형식](V2_NOTES_AUDIT_DISCLOSURE_KR.md)을 참고하세요.

## 비밀값 소유권

`ShieldedAddress`에는 공개키만 들어 있습니다. 각 `PrivacyMaterial`과 `RootSeed`는 사용 후 닫으세요.
`useBytes`는 임시 복사본을 지웁니다. 내보낸 배열은 앱에서 지우고 `exportHex()`는 피하세요.
루트 서명, 노트 평문, 비공개 증명 입력은 로그에 남기지 마세요.

`rootFingerprint`는 `SHA256("clairveil.root-fingerprint.v1" || seed)`로 계산하는 로컬 식별자입니다.
`SHA256(seed)`는 입금 노트 복구용 AES 키이므로 식별자로 드러내면 안 됩니다.

JVM 문자열과 불변 숫자, 런타임에서 생기는 복사본은 확실히 지울 수 없습니다. 운영 환경의
개인키 연산에는 보안 검토를 거친 구현을 사용하세요.
