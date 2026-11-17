# V2 런타임과 노트 동기화

## 범위

기준은 Clairveil `v0.6.1`, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`입니다.
`operation.ClairveilV2Reader`는 Cosmos와 EVM의 읽기 흐름을 공유합니다.
`core.query.ClairveilV2ReadQueries`, `V2RuntimeSource`, `V2NoteRecoveryProvider`,
`ClairveilNoteStore`에 의존하며 signer, prover, 방송기, DB 엔진이나 고정 네트워크를 포함하지 않습니다.
REST 구현은 operation 밖의 `query`에 있습니다.

기본 [지갑 API](WALLET_API_KR.md)의 공통 읽기 경로이며 V1 writer·codec·scan fallback은 제거했습니다.
홈 화면은 `ClairveilWalletReader.open(...).refreshBalance(asset)` 또는 거래용 월렛의 같은 메서드를 사용합니다. 한 번의 refresh에서 runtime 높이를 한 번만 정하고, 저장된 커서부터 이어서 각 nullifier를 해당 높이에 최대 한 번 조회합니다. 별도로 최신 높이 inventory를 다시 요청하지 않습니다. 스캔 미완료나 사용 여부 미확인을 숫자형 가용액으로 표시하지 않으며, 같은 예약 저장소·영속 index key를 연결해야 `available`을 제공합니다.
Cosmos V2와 명시적인 downstream EVM V2 adapter도 같은 runtime과 예약 경계를 사용합니다.
로컬 Cosmos 노드·Prover 실행은 [명시적 E2E 테스트](COSMOS_V2_LOCAL_E2E_KR.md)로 검증합니다.
검토된 native 비밀 연산과 실기기 E2E는 별도 작업입니다.

## 신뢰할 런타임

`V2RuntimeTrust`에는 별도로 인증된 chain ID, genesis nonce, initial height와 정확한 typed circuit
identity를 넣습니다. 인증되지 않은 동일 조회 응답을 신뢰 기준으로 그대로 사용하면 안 됩니다.
Endpoint는 앱이 지정합니다. `ClairveilV2RuntimeLoader`는 관측한 chain ID부터 검사한 뒤 조회합니다.

| 요청 | 규칙 |
| --- | --- |
| `GET /clairveil/privacy/v2/audit/configuration` | 확정된 `state_height` 선택 |
| `GET /clairveil/privacy/v2/audit/key_schedule` | 같은 높이 |
| `GET /clairveil/privacy/v2/audit/keys/{epoch}` | 같은 높이의 활성 epoch |
| 기존 `circuit_config` / `disclosure_config` | 신뢰 기준·V2 계약 대조 및 노드 준비 정보 |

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
해당 태그의 manifest 플래그는 V2 proving 준비 상태가 아니므로 독립적으로 검증한 로컬 VK를 막으면 안 됩니다.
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
  `VERIFIED_UNSPENT`입니다. 누락·중복·잘못된 값·조회 실패는 `UNKNOWN`이고 확인한 spent는 유지합니다.
  취소는 상위 호출로 전달합니다.
- 노트, status, spent 증거, 커서, 검증 snapshot과 정확한 V2 scope를 같은 DB transaction으로 저장하고
  예상 이전 커서도 그 안에서 비교합니다. 실패하면 전부 그대로여야 합니다. In-memory reference도
  이 계약을 따르며 Custom Room/SQL store 역시 이를 구현해야 합니다.
- Row v3를 불러오면 캐시 미사용 상태를 강등하고 Merkle path는 복원하지 않습니다. Inventory 새 조회로
  genesis replay 없이 status를 복구합니다. 누락·손상 checkpoint, 노트 전체성과 reorg 복구는 여전히
  앱이 검증한 checkpoint/backfill 및 reservation·제출 journal 정책이 필요합니다.

저장 암호화, 프로세스 간 transaction·locking, 복구 UI, reserve 잔액, 자산 표시 정보와 일반 서명은
앱 책임입니다. Row codec 자체는 평문입니다.

## 비밀 수명과 이관

`ShieldedAddress`에는 공개키만 둡니다. `PrivacyMaterial`은 root seed를 필수로 받고
root/spend/view/disclosure를 각각 독립적인 `SecretBytes32`로 소유합니다. 암묵적인 0 seed는 없습니다.
Material의 명시적 copy는 비밀 buffer도 독립 복사합니다.
Deposit 복구는 `V2NoteCipher`를 사용하며 legacy decoder·암묵적인 seed 기본값은 없습니다.
계정 wrapper DTO에 root signature를 보관하지 않습니다.

`SecretBytes32`, material과 정확히 32바이트인 `RootSeed`는 로그 가리기와 `close()`를 지원합니다.
`useBytes`는 성공·실패 모두 임시 배열을 정리합니다. Export 배열은 호출자가 소유하고 `exportHex()`의
문자열은 지울 수 없습니다. Account root signature와 prover export도 비밀이므로 기록하거나 신뢰하지
않는 서비스에 보내지 않습니다.

SDK 전용 `rootFingerprint`는 이제 `clairveil.root-fingerprint.v1 || seed`의 해시여서 deposit AES 키인
`SHA256(seed)`와 구분됩니다. 체인 식별자·백업·암호화 키가 아닙니다. 이전 fingerprint로 인덱싱한 앱
메타데이터는 이관해야 합니다. 이전 값은 민감하며 이번 변경으로 과거 노출까지 없앨 수는 없습니다.

소유한 AES/KDF 키와 평문은 가능한 경로에서 정리하지만 JVM BigInteger, 문자열, JIT/GC/provider
복사본과 export는 확실히 지울 수 없습니다. Scalar 연산도 아직 가변 시간입니다. 노출을 줄이는
보강이지 secure-memory·상수 시간·전체 운영 준비 보장은 아닙니다.

## Fixture

`privacy_runtime_v2_go_v0_6_1.json`은 해당 태그의 Go protobuf JSON·바이너리 marshal, key/소유 증명
API와 공개 Go key-record parser로 생성합니다. Genesis/예약 활성화/uint64 최대 epoch 및 합성
deposit, 분할 transfer/batch, 출력 없는 withdraw 응답과 Go 복구 암호문을 포함합니다. 실제 실행된
거래나 유효한 거래 proof가 아닌 오프라인 계약 fixture입니다. 기존 노트·Disclosure와 감사 KAT 4개도 유지합니다.

```sh
bash tools/generate-runtime-fixture.sh /path/to/clairveil
```

별도 태그 추출 디렉터리에서 JSON을 stdout으로 출력하므로 upstream을 수정하지 않습니다. 암호문
재생성은 무작위입니다. 언어 간 바이트, route·헤더, 잘못된 pin/소유 증명, uint64 epoch, 부분 재시작,
commit 실패, checkpoint 외부 변경, spent 복구, 증거 부재, 취소, 키 교체와 비밀 수명을 테스트합니다.
