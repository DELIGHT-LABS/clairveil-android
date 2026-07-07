# Remaining Work Split (KR)

이 문서는 최신 Clairveil `tx.proto`, `query.proto` 기준 public model 확정 작업 이후,
남은 구현을 두 명이 병렬로 진행하기 위한 역할 분배 문서입니다.

전제는 아래와 같습니다.

- `clairveil-android`는 단일 Android/Kotlin SDK artifact입니다.
- Cosmos `tx.proto`, `query.proto`는 canonical contract입니다.
- EVM precompile은 같은 privacy semantics를 ABI calldata로 번역하는 chain surface입니다.
- Maroo 같은 특정 체인 이름은 SDK core model에 들어가지 않습니다.
- 앱 구현체는 signer, endpoint, local storage implementation, UI step orchestration을 담당합니다.

## 현재 먼저 머지되어야 하는 공통 기반

두 명이 나눠 들어가기 전에 아래 public surface가 먼저 머지되어 있어야 합니다.

- Deposit request에 `proofBytes` 자리
- Transfer payload `v3`
- Transfer output `viewTags`
- Self-view disclosure payload 자리
- Disclosure payload `v4` model
- Scan cursor `height + sequence`
- Scan event/query model
- Batch nullifier status model
- Audit/disclosure/circuit/reserve query model
- Gateway/query API surface

이 공통 기반이 들어가면 이후 작업은 아래처럼 나누면 됩니다.

## 역할 A: Protocol / SDK Contract 담당

A는 Android SDK가 만드는 payload, proof request, protobuf message가
Clairveil reference implementation과 맞는지 책임집니다.

핵심 목표:

```text
Go SDK fixture와 Android SDK 결과가 payload/hash/protobuf contract 기준으로 일치한다.
```

주요 담당 패키지:

```text
io.clairveil.core
io.clairveil.prover
io.clairveil.cosmos
io.clairveil.conformance
```

### A-1. Deposit proof 구현

현재 public model에는 `DepositSubmitRequest.proofBytes` 자리가 열려 있습니다.
남은 작업은 실제 proof 생성과 검증 contract를 맞추는 것입니다.

해야 할 일:

- Clairveil reference의 deposit proof assignment 확인
- deposit amount, asset id, note commitment binding 규칙 Android로 포팅
- deposit proof 생성 경로 결정
  - remote prover route가 제공되면 HTTP client 추가
  - 제공되지 않으면 local/native/helper proof 전략 별도 정의
- Cosmos `MsgDeposit.proof` field 5 인코딩 검증
- deposit proof fixture test 추가

완료 조건:

- proof 없는 deposit을 최신 Clairveil contract 대상으로 보낼 수 없다는 점이 명확히 처리됨
- proof 있는 deposit protobuf encoding이 `tx.proto`와 일치함
- fixture 기반 regression test가 있음

### A-2. Transfer payload v3 완성

현재 Android는 transfer payload `v3`, view tag field, self-view disclosure field 자리가 있습니다.
하지만 최신 contract 기준 완성까지는 self-view disclosure 생성/검증이 더 필요합니다.

해야 할 일:

- self-view disclosure payload 생성
- self-view disclosure digest 생성
- transfer payload hash가 Go SDK `v3`와 완전히 같은지 fixture로 검증
- prover request JSON이 `view_tag_hexes`, `self_view_disclosure_*`를 정확히 포함하는지 검증
- legacy `v1/v2` payload replay 방지 정책 정리

완료 조건:

- Android가 만든 prepared transfer payload hash가 Go SDK fixture와 일치함
- transfer prover request가 최신 Clairveil prover contract와 일치함
- view tag 개수, 길이, output index 정렬이 테스트됨

### A-3. Disclosure v4 구현

현재 `DisclosureV4Payload` public model은 추가되어 있습니다.
남은 작업은 실제 decode/decrypt/verify 로직입니다.

해야 할 일:

- public disclosure payload JSON decode
- recipient-encrypted disclosure decrypt
- audit disclosure decrypt
- self-view disclosure decrypt
- disclosure digest recompute
- on-chain digest와 비교하는 verification report 구현
- 기존 `DisclosurePayload`와 최신 `DisclosureV4Payload` migration 방향 정리

완료 조건:

- user/audit/self-view plane을 구분해서 복호화 가능
- disclosure digest mismatch를 명확한 SDK error로 반환
- tx history에서 받은 disclosure payload를 앱이 검증할 수 있음

### A-4. Cosmos protobuf encoder 최신화 검증

Cosmos는 SDK의 canonical spec 기준입니다.
EVM adapter도 결국 이 의미 모델을 ABI로 번역해야 하므로 Cosmos encoding이 먼저 정확해야 합니다.

해야 할 일:

- `MsgDeposit` field 1-5 검증
- `MsgTransfer` field 1-17 검증
- `MsgWithdraw` reserved field 5, 6 미포함 유지 검증
- prepared withdraw relay submit의 `creator` semantics 검증
- protobuf binary golden test 추가

완료 조건:

- 최신 `tx.proto` 기준 wire field 누락이 없음
- withdraw legacy dummy output field가 Cosmos message에 들어가지 않음
- relay withdraw에서 relayer/payload recipient 의미가 섞이지 않음

### A-5. Conformance fixture 테스트

Clairveil repo의 conformance fixture를 Android test로 가져와 실제 의미 검증을 붙입니다.

해야 할 일:

- missing fixture 추가
  - `privacy_note_reservation_contract.json`
  - `privacy_relay_withdraw_contract.json`
- wallet golden vector 검증
- browser signer provider contract 검증
- prover HTTP API contract 검증
- transfer payload v3 hash 검증
- disclosure v4 digest 검증

완료 조건:

- 단순 JSON load가 아니라 Android SDK 산출물과 fixture 값을 비교함
- CI에서 unit test로 fixture contract가 깨지면 바로 실패함

## 역할 B: Runtime / Chain Integration 담당

B는 Android SDK가 실제 체인/노드/prover와 통신할 때
scan, query, storage, EVM precompile flow가 안정적으로 동작하는지 책임집니다.

핵심 목표:

```text
앱에서 deposit, note scan, transfer, withdraw, relayed withdraw가 실제 chain surface 기준으로 안정적으로 돈다.
```

주요 담당 패키지:

```text
io.clairveil.evm
io.clairveil.cosmos query runtime
io.clairveil.storage
sample app integration
```

### B-1. `/scan_events` 기반 note scan 구현

기존 raw event scan은 compatibility fallback으로 남기고,
신규 wallet scan은 `/clairveil/privacy/v1/scan_events`를 우선 사용해야 합니다.

해야 할 일:

- `after_height`, `after_sequence`, `limit`, `event_types` request 구현
- `next_height`, `next_sequence`, `has_more` cursor 처리
- empty page인데 `has_more=true`인 케이스 처리
- `scan_format_version`, `view_tag_version` 검증
- unsupported version이면 cursor를 전진시키지 않음
- `ScanOutput`에서 commitment, cipher text, encrypted note, view tag, output index 파싱
- raw `/events` fallback 유지

완료 조건:

- 앱 재시작 후 scan으로 shielded balance를 복구할 수 있음
- height만 쓰는 cursor가 아니라 height+sequence cursor가 저장됨
- unsupported scan version에서 조용히 note를 놓치지 않음

### B-2. Batch nullifier query 구현

spent 여부는 note별 single query보다 batch query를 우선 사용해야 합니다.

해야 할 일:

- `/clairveil/privacy/v1/nullifiers` POST 구현
- 필요하면 GET query fallback 구현
- chunk size 정책 정의
- scan 결과 note에 spent status 반영
- query 실패 시 balance를 잘못 증가시키지 않도록 error 처리

완료 조건:

- 이미 쓴 note가 app restart 후에도 spent로 복구됨
- nullifier 재사용으로 인한 revert를 사전에 줄임
- batch query 실패/부분 실패가 UI에 명확히 전달됨

### B-3. Provider query runtime 구현

public model은 열려 있으므로 실제 HTTP parsing을 채웁니다.

해야 할 일:

- `getCommitmentInfo`
- `getAuditConfig`
- `getDisclosureConfig`
- `getCircuitConfig`
- `getReserve`
- `checkNullifiers`
- `getScanEvents`
- `TreeState` full field parsing

완료 조건:

- chain report가 raw JSON 문자열에 의존하지 않고 typed model을 제공함
- 앱이 privacy readiness를 SDK 결과만 보고 판단할 수 있음

### B-4. EVM precompile ABI 최신화

EVM은 Cosmos message와 같은 의미를 ABI calldata로 포장하는 계층입니다.
최신 precompile ABI 확정에 맞춰 adapter를 정리해야 합니다.

해야 할 일:

- latest Clairveil/Maroo EVM precompile ABI 확인
- transfer에 self-view disclosure, view tags가 ABI로 들어가는지 확인
- deposit proof가 EVM ABI에 들어가는지 확인
- withdraw legacy dummy fields가 남아 있는지 확인
- 필요한 경우 versioned ABI adapter 분리

권장 구조:

```text
core public model
  -> Cosmos protobuf encoder
  -> Cosmos Msg

core public model
  -> EVM precompile ABI adapter
  -> ABI calldata
```

완료 조건:

- SDK core model에 특정 체인 이름이 들어가지 않음
- ABI 차이가 있으면 versioned adapter로 격리됨
- EVM tx revert reason/failure resolver가 최신 ABI 기준으로 동작함

### B-5. Durable storage interface 정리

현재 storage는 테스트와 샘플 중심입니다.
실제 앱에서는 note, cursor, spent state가 안전하게 복구되어야 합니다.

해야 할 일:

- chain id + account + shielded address 기준 partition
- note persistence model 정리
- scan cursor `height + sequence` 저장
- spent/nullifier status 저장
- rescan/reset/rollback API 정리
- Android 앱이 EncryptedSharedPreferences, Room, SQLCipher 등으로 구현할 수 있는 interface 유지

완료 조건:

- 앱 재시작 후 local cache만으로 balance를 만들지 않고 scan 결과와 spent query로 복구함
- SDK는 저장소 구현체를 강제하지 않지만 production app이 끼울 수 있는 contract를 제공함

### B-6. App E2E 검증

SDK만 맞아도 실제 앱 flow가 깨질 수 있으므로 샘플앱에서 E2E를 계속 확인합니다.

해야 할 일:

- local node/prover/REST/EVM RPC 기준 endpoint 정리
- adb reverse 설정 문서화
- deposit 후 scan
- transfer 후 scan
- withdraw 후 spent 반영
- relayed withdraw에서 최종 withdraw tx payer가 relayer인지 확인
- merge/zero-note 준비 tx는 user fee인지 확인
- tx hash copy/log 확인

완료 조건:

- transparent balance, shielded balance, note list, spent state가 일관됨
- relay withdraw에서 recipient balance 0이어도 gas payer가 recipient로 잡히지 않음
- 실패 시 SDK error message가 앱 로그에 복사 가능한 형태로 노출됨

## 같이 봐야 하는 경계

아래 항목은 한 명이 단독으로 결정하면 꼬일 수 있으므로 같이 확인해야 합니다.

### 1. Deposit proof route

Deposit proof가 remote prover로 갈지, local/native proof로 갈지 정해야 합니다.

A가 proof contract를 보고,
B가 실제 node/precompile이 어떤 입력을 요구하는지 확인합니다.

### 2. EVM ABI와 Cosmos proto 차이

Cosmos proto는 canonical spec입니다.
하지만 EVM ABI는 field 순서와 타입이 따로 존재합니다.

A가 의미 모델을 고정하고,
B가 ABI adapter에서만 차이를 처리합니다.

### 3. Scan cursor migration

기존 앱/스토리지에 height-only cursor가 남아 있을 수 있습니다.

A는 model invariant를 잡고,
B는 migration/fallback 정책을 잡습니다.

### 4. Disclosure migration

기존 `DisclosurePayload`는 단순 모델이고,
최신 `DisclosureV4Payload`는 user/audit/self-view plane을 가집니다.

A가 최신 검증 로직을 만들고,
B가 앱 tx history/decrypt UI에 연결합니다.

## 추천 진행 순서

### Step 1. A/B 공통 PR 머지

public model, protocol constant, query model, disclosure model, gateway surface를 먼저 머지합니다.

### Step 2. A 작업

1. transfer payload v3 fixture 검증
2. self-view disclosure 생성
3. disclosure v4 verification
4. deposit proof strategy 구현
5. Cosmos protobuf golden test
6. conformance fixture test

### Step 3. B 작업

1. `/scan_events` runtime 구현
2. batch nullifier query 구현
3. provider query typed parsing
4. EVM ABI 최신화
5. storage cursor/spent persistence 정리
6. app E2E 검증

### Step 4. 합류 검증

둘이 마지막에 아래 플로우를 같이 확인합니다.

```text
derive privacy material
  -> deposit with proof
  -> scan_events recovery
  -> transfer v3 with view tags + disclosure
  -> scan recipient/change notes
  -> spent nullifier refresh
  -> withdraw
  -> relayed withdraw
  -> app restart
  -> rescan balance recovery
```

## PR 분리 제안

### PR 1. Public model alignment

담당: 공통

- protocol constants
- tx/query public model
- gateway surface
- thin contract tests

### PR 2. Transfer/disclosure contract

담당: A

- transfer v3 conformance
- self-view disclosure
- disclosure v4 verification
- prover request alignment

### PR 3. Deposit proof

담당: A

- deposit proof model completion
- proof generation/transport
- protobuf encoding test

### PR 4. Scan/query runtime

담당: B

- scan events
- batch nullifiers
- typed config/reserve queries
- cursor handling

### PR 5. EVM precompile runtime

담당: B

- latest ABI adapter
- EVM failure resolver updates
- relay withdraw verification

### PR 6. Storage/app E2E

담당: B 중심, A support

- durable note/cursor/spent contract
- local/testnet E2E
- app integration adjustments

## 작업 완료 기준

최소 완료 기준:

- `:clairveil:ktlintCheck` 통과
- `:clairveil:testDebugUnitTest` 통과
- latest Clairveil fixture 기반 contract test 통과
- local node/prover 기준 deposit, scan, transfer, withdraw, relayed withdraw E2E 확인

릴리즈 후보 기준:

- Cosmos proto 기준 field 누락 없음
- EVM ABI 차이는 adapter 내부로 격리됨
- app restart 후 scan으로 shielded balance 복구 가능
- spent note가 nullifier query로 복구 가능
- disclosure payload decrypt/verify 가능
- prover error가 typed error로 노출됨
- chain-specific naming이 core SDK에 없음
