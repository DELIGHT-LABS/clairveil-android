# 지갑이 내 노트를 찾는 과정

[English](V2_RUNTIME_AND_SCAN.md) · [지갑 연동](WALLET_API_KR.md) · [저장과 복구](WALLET_RECOVERY_KR.md)

화면에서 `refreshBalance(asset)`를 부르면 SDK는 다음 순서로 처리합니다.

1. 설정한 네트워크가 맞는지 확인하고 이번 조회의 기준이 되는 확정 블록 높이를 고릅니다.
2. 저장된 **커서**(스캔 위치)부터 읽어 내 노트를 복호화하고, 노트와 진행 위치를 함께 저장합니다.
3. 같은 높이에서 **nullifier**(이미 쓴 노트를 구별하는 체인 표식)를 확인합니다. 응답이 없다는 건 ‘미사용’이 아니라 ‘모름’입니다.
4. 스캔과 사용 여부 확인이 끝났고 해당 계정의 예약 인덱스가 있을 때만 예약액을 뺀 잔액을 반환합니다. 그 전에는 `available`이 null입니다.

Cosmos와 EVM 모두 같은 절차를 씁니다. 서명기나 증명 서버는 필요 없고, 이전 방식의 이벤트 로그 스캔으로 대체하지 않습니다. 아래 표는 자체 조회 전송 계층이나 노트 저장소를 구현할 때 참고할 상세 규격입니다.

## 신뢰할 런타임

`V2RuntimeTrust`에는 별도로 인증된 chain ID, genesis nonce, initial height와 정확한 typed circuit
identity를 넣습니다. 인증되지 않은 동일 조회 응답을 신뢰 기준으로 그대로 사용하면 안 됩니다.
Endpoint는 앱이 지정합니다. `ClairveilV2RuntimeLoader`는 관측한 chain ID부터 검사한 뒤 조회합니다.

| 요청 | 규칙 |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | 확정된 `state_height` 선택 |
| `GET /clairveil/privacy/v2/audit/key_schedule` | 같은 높이 |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | 같은 높이의 활성 epoch |
| `circuit_config` / `disclosure_config` | 신뢰 기준·V2 계약 대조 및 노드 준비 정보 |

블록 식별자를 제공하는 노드에서는 감사 설정·키 일정·활성 키·회로 설정·공개 설정을 같은 확정 높이로 조회하고, 그 블록을 다시 확인한 뒤 결과를 재사용합니다. 아직 블록을 한 번도 고정하지 않았고 블록 조회를 지원하지 않는 노드라면 기존 방식으로 처리합니다. 회로·공개 설정은 최신값을 대조하되 감사 키 일정과 키는 감사 설정의 높이에서 읽고, 이 결과는 캐시하지 않습니다. 이미 블록을 고정한 뒤 식별자를 조회할 수 없으면 `QUERY_UNAVAILABLE`, 같은 높이의 해시가 충돌하면 `INVALID_CURSOR`입니다. 어느 쪽도 최신값으로 대체하지 않습니다.

높이 고정 요청은 `x-cosmos-block-height`를 사용합니다. 기본 HTTP 구현은 응답의 이 헤더 또는
`grpc-metadata-x-cosmos-block-height`로 높이를 확인합니다. 두 헤더 또는 중복 값이 있으면 모두 요청한 높이와 일치해야 합니다.
게이트웨이가 이 헤더를 전달하도록 설정하세요. configuration/schedule/key의 응답 높이도 같아야 하며,
custom transport의 기본 메서드는 최신 상태로 대체하지 않고 실패합니다.
Scan/nullifier 응답에는 `state_height`가 없으므로 헤더 준수는 신뢰할 조회 제공자의 계약입니다.
응답 본문만으로 높이를 독립적으로 증명하는 구현은 아닙니다.

정규 consensus identity 바이트, 정확한 261바이트 key record, 결정적 key ID, 소수 부분군 공개키,
저장 prefix/epoch, 활성화·origin 정보와 Schnorr 소유 증명을 검사합니다. Epoch는 `BigInteger`로
uint64 전체를 지원합니다. 높이·scan sequence는 음수가 아닌 signed `Long` 범위이며 overflow는
거부합니다. 소유 증명은 거버넌스 승인이나 체인 포함 증명이 아닙니다. Light client/저장 증명 검증은
없으므로 신뢰할 조회 제공자가 필요합니다.

`schedule.halted`와 노드의 `manifestAvailable` 진단 값을 구분합니다.
manifest 플래그는 V2 proving 준비 상태가 아니므로 독립적으로 검증한 로컬 VK를 막으면 안 됩니다.
중단은 새 spend를 막지만 읽기 복구를 막지 않고, 과거 scan 키가 현재 active epoch와 같을 필요도 없습니다.

`CommitmentPathsAtRoot`의 `snapshotHeight`는 root 생성 높이이지 조회 블록 높이가 아닙니다.
Wallet은 0으로 이 값을 조회하고, 별도 `stateHeight`를 `x-cosmos-block-height`로 고정합니다.
Root·leaf count·반환 metadata 높이 범위를 검사하며 빈 블록 때문에 동일한 root를 거부하면 안 됩니다.
해당 query의 custom adapter도 별도 nullable `stateHeight` 인자를 구현해야 합니다.

## 연동

```kotlin
val wallet = client.wallet(network, material, storage, proving)
var progress = wallet.synchronize(maxPages = 20)
while (progress.hasMore) progress = wallet.synchronize(maxPages = 20)
val inventory = wallet.inventory(asset)
```

실행 주기·취소·암호화 저장소·UI는 앱 책임이고 wallet이 공통 reader와 예약 대조를 조립합니다.
고급 읽기 전용 연동에는 `ClairveilV2Reader`를 직접 사용할 수 있습니다.
`JvmClairveilCryptography.forDevelopmentOnly()`는 명시적인 개발 구현이지 상수 시간 운영 backend가 아닙니다.
이미 바인딩된 V1 partition을 재사용하지 않습니다.

## 스캔과 저장

- `POST /clairveil/privacy/v1/privacy_scan`에 명시적인 `AUDIT_V2` profile을 사용합니다. Feed와 payload
  버전은 다르며 V1/event/log fallback은 없습니다.
- Protobuf JSON, envelope 종류, 인덱스, summary/output/감사 식별 정보, disclosure와 공개 digest를
  검사합니다. V2에는 출력별 audit ECIES가 없고 deposit/change는 빈 disclosure sentinel을 사용합니다.
  Withdraw는 출력이 없습니다.
- 이벤트 출력 전부가 모인 뒤 노트를 반영합니다. 중간 summary/output과 배치 self-view 상태를 커서와
  함께 저장합니다. 복원한 조각이 커서와 다르면 임의로 되감지 않고 실패합니다. Checkpoint 배열도
  독립 소유해 외부 변경이 저장 상태를 바꾸지 못하게 합니다.
- 소유자, commitment, 자산 field와 출력 인덱스에 묶인 view tag를 검사합니다. 복호화만으로 포함·지출
  권한을 인정하지 않습니다. 모르는 자산은 field 식별자로 보존합니다. Inventory는 정규 field로
  필터링하고 commitment 변경 없이 요청한 denom을 연결합니다. Registry 조회는 별도로 제공합니다.
- 빈 증분 scan에서도 기존 nullifier를 같은 높이에서 다시 조회합니다. 명시적인 Boolean `used: false`만
  `VERIFIED_UNSPENT`입니다. 누락·중복·잘못된 값·조회 실패는 잔액에서 `UNKNOWN`입니다. 사용 기록이 있는 노트는 노드가 미사용이라고 응답해도 지출에 쓰지 않습니다. [계정별 캐시와 체크포인트 버전](WALLET_REFRESH_KR.md)을 참고하세요.
  취소는 상위 호출로 전달합니다.
- 노트, status, spent 증거, 커서, 검증 snapshot과 정확한 V2 scope를 같은 DB transaction으로 저장하고
  예상 이전 커서도 그 안에서 비교합니다. 실패하면 전부 그대로여야 합니다. In-memory reference도
  이 계약을 따르며 Custom Room/SQL store 역시 이를 구현해야 합니다.
- Row v3를 불러오면 캐시 미사용 상태를 강등하고 Merkle path는 복원하지 않습니다. Inventory는 현재 증거를 평가해 반환할 뿐 커서를 전진시키지 않습니다. 스캔은 제네시스 재생 없이 소비 상태와 체크포인트를 저장합니다. 누락·손상 checkpoint, 노트 전체성과 reorg 복구는 여전히
  앱이 검증한 checkpoint/backfill 및 reservation·제출 journal 정책이 필요합니다.

저장 암호화, 프로세스 간 transaction·locking, 복구 UI, reserve 잔액, 자산 표시 정보와 일반 서명은
앱 책임입니다. Row codec 자체는 평문입니다.

## 비밀값 소유권

`ShieldedAddress`에는 공개키만 들어 있습니다. `PrivacyMaterial`은 루트 키, 지출 키, 조회 키, 선택적 공개 키를 소유하고, 복사본은 독립된 버퍼를 갖습니다. 사용 후에는 원본 `RootSeed`와 `PrivacyMaterial`을 각각 닫으세요. `useBytes`는 오류가 나도 임시 복사본을 지웁니다. 앱으로 내보낸 배열은 앱이 지워야 합니다. JVM 문자열은 지울 수 없으므로 `exportHex()`를 피하고, 루트 서명·노트 평문·비공개 증명 입력은 로그에 남기지 마세요.

`rootFingerprint`는 `SHA256("clairveil.root-fingerprint.v1" || seed)`로 계산하는 로컬 식별자입니다. 백업이나 체인 ID, 암호화 키가 아닙니다. 입금 노트 복구용 AES 키인 `SHA256(seed)`를 식별자로 노출하지 마세요. [저장 데이터 이관](WALLET_RECOVERY_KR.md) 시 이전 인덱스도 비공개로 다뤄야 합니다.

JVM의 문자열과 불변 숫자, 런타임이 만든 복사본은 확실히 지울 수 없습니다. 운영 환경에서 개인키 연산에는 보안 검토를 거친 구현을 사용하세요.

## Fixture

`privacy_runtime_v2_go_v0_6_1.json`은 해당 태그의 Go protobuf JSON·바이너리 marshal, key/소유 증명
API와 공개 Go key-record parser로 생성합니다. Genesis/예약 활성화/uint64 최대 epoch 및 합성
deposit, 분할 transfer/batch, 출력 없는 withdraw 응답과 Go 복구 암호문을 포함합니다. 실제 실행된
거래나 유효한 거래 proof가 아닌 오프라인 계약 fixture입니다.

```sh
bash tools/generate-runtime-fixture.sh /path/to/clairveil
```

별도 태그 추출 디렉터리에서 JSON을 stdout으로 출력하므로 upstream을 수정하지 않습니다. 암호문
재생성은 무작위입니다. 언어 간 바이트, route·헤더, 잘못된 pin/소유 증명, uint64 epoch, 부분 재시작,
commit 실패, checkpoint 외부 변경, spent 복구, 증거 부재, 취소, 키 교체와 비밀 수명을 테스트합니다.
