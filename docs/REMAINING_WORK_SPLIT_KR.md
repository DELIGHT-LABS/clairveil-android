# v0.4.0 작업 분담 기록

> 과거 브랜치의 작업 기록입니다. 현재 SDK의 지원 범위나 연동 방법은 [문서 안내](README_KR.md)를 기준으로 보세요.

이 문서는 Clairveil `v0.4.0`, 현재 Clairveil JS main, Clairveil-compatible Maroo privacy ABI 기준으로
`clairveil-android`가 맞춰야 하는 runtime/SDK 작업의 현재 상태와 후속 작업 경계를 정리합니다.

## 현재 브랜치에서 반영된 SDK 작업

### 1. privacy_scan v2 runtime

`/clairveil/privacy/v1/privacy_scan` typed cursor 기반 scan을 SDK runtime에 반영했습니다.

- `PrivacyScanCursorV1(height, globalSequence, outputIndex)`를 그대로 저장합니다.
- `PrivacyScanSummaryV2`와 `PrivacyScanOutputV2`가 page 경계를 넘어 나뉘어 와도
  `PrivacyScanPageAccumulator`가 output count를 채운 뒤에만 event로 노출합니다.
- 마지막 page에서 summary/output이 덜 온 상태면 cursor를 전진시키지 않고 실패합니다.
- legacy event scan은 compatibility fallback으로만 유지합니다.

### 2. note-store cursor/spent commit

scan 결과를 note, nullifier status, spent nullifier, cursor 단위로 따로따로 저장하지 않고
`ClairveilNoteStoreScanCommit`으로 한 번에 commit하도록 정리했습니다.

- production store가 cursor만 먼저 저장하거나 note만 먼저 저장해서 balance가 깨지는 상황을 줄입니다.
- `setNullifierStatuses`, `listTracked`, `getPrivacyScanCursor`, `setPrivacyScanCursor`의 기본 구현은
  fail-closed입니다.
- host app이 Room, SQLCipher, EncryptedSharedPreferences 등으로 store를 구현할 때도 같은 contract를 따릅니다.

### 3. batch nullifier/spent recovery

spent 여부 복구는 batch nullifier query를 우선 사용하도록 SDK 흐름을 정리했습니다.

- scan으로 복구한 note는 nullifier status와 함께 저장됩니다.
- 이미 사용된 note가 app restart 이후에도 spendable로 되살아나는 케이스를 막습니다.
- nullifier query나 store persistence가 확실하지 않으면 verified-unspent note로 취급하지 않습니다.

### 4. query/readiness surface

Cosmos runtime 기준으로 최신 query surface를 SDK 문서와 public API 흐름에 맞췄습니다.

- audit config
- disclosure config
- circuit config
- reserve state
- batch nullifier
- asset registry by denom/id
- `CommitmentPathsAtRoot`
- `privacy_scan`

### 5. CommitmentPathsAtRoot

multi-input operation은 선택된 input note들의 Merkle path를 현재 tree root 기준 snapshot으로 다시 가져옵니다.

- transfer/withdraw/batch transfer 직전에 최신 tree root를 가져옵니다.
- 선택된 commitment들을 같은 root/snapshot height로 `CommitmentPathsAtRoot` 조회합니다.
- 응답에 빠진 commitment가 있으면 payload를 만들지 않습니다.

### 6. Cosmos batch transfer

Cosmos 쪽에는 `MsgBatchTransfer` 고수준 flow를 추가했습니다.

- input note selection
- batch transfer plan
- current-root Merkle path refresh
- reservation acquire
- audit config binding
- prover `/v1/proofs/batch-transfer`
- `MsgBatchTransfer` submit
- broadcast evidence 기록

EVM 쪽에도 같은 16x32 payload를 사용하는 single-proof 고수준 flow를 추가했습니다.
Maroo ABI가 제공하는 2x2 request array 기반 direct/authorized batch는 저수준 submit API로 별도 지원합니다.

- 고수준 single-proof: input selection, current-root path refresh, reservation, batch prover, submit
- 저수준 direct batch: caller가 개별 2x2 payload/proof와 batch id를 준비해 submit
- authorized variant: chain contract에서 정의한 authorization을 caller가 준비하고 SDK가 ABI packing/sign/broadcast
- receipt verification과 calldata/event recovery 모두 batch item 단위로 검증

### 7. reservation lifecycle

multi-input transfer, withdraw, relayed withdraw, batch transfer에서 note를 안전하게 쓰기 위한
reservation lifecycle을 보강했습니다.

- Reserved
- Proving
- ProofReady
- BroadcastAttempting
- Submitted
- Unknown
- ConfirmedSpent
- ReplanRequired
- ManualReview
- Released
- Failed

핵심 정책:

- ProofReady에서 Submitted/Unknown으로 가려면 broadcast attempt evidence가 있어야 합니다.
- tx hash, tx bytes hash, sign doc hash가 전혀 없는 ambiguous broadcast는 Unknown으로 보내지 않고 ManualReview로 보냅니다.
- relay handoff 이후에는 단순 replan으로 되돌리지 않습니다.
- operation success evidence가 필요한 경우, 같은 operation의 모든 input evidence가 맞아야 spent 확정됩니다.
- stale lease나 rollback 실패는 가능한 한 ManualReview로 격리합니다.

### 8. relayed withdraw chain time

relayed withdraw submit 검증은 local device time이 아니라 최신 chain block time을 받아서 처리하도록 바꿨습니다.

- `PreparedWithdrawSubmitRequest(payload, chainNowUnix)`
- `submitPreparedWithdraw(payload, chainNowUnix)`
- `submitPreparedWithdrawAsRelayer(payload, chainNowUnix)`

기존처럼 `chainNowUnix` 없이 submit하면 fail-fast합니다.

### 9. EVM runtime/capability 정리

EVM은 특정 체인 이름이 아니라 configured Clairveil EVM privacy precompile로 취급합니다.

- chain-specific naming 제거
- `ClairveilEvmPrecompileCapabilities` 추가
- transfer/withdraw/relayed withdraw 지원 여부를 capability로 사전 검사
- EVM single-proof/direct/authorized batch transfer capability와 ABI 지원
- unsupported operation은 proof 생성 전 fail-fast

### 10. conformance fixture 최신화

Android test fixture는 현재 local `clairveil/x/privacy/client/sdk/conformance/testdata`와 동일합니다.

포함 fixture:

- `privacy_note_reservation_contract.json`
- `privacy_relay_withdraw_contract.json`
- `privacy_batch_transfer_v1_contract.json`
- `privacy_batch_joinsplit_v1_contract.json`
- `privacy_disclosure_blinding_v1_contract.json`
- `privacy_prover_http_api_contract.json`
- wallet/browser reference fixtures

## 이번 PR 이후 남는 작업

### 1. host app production storage 구현

SDK는 storage interface와 in-memory test implementation을 제공합니다.
실제 앱은 아래 contract를 영속 저장소로 구현해야 합니다.

- `ClairveilNoteStore`
- `ClairveilNoteReservationStore`

필수 조건:

- chain id, account, shielded address 기준으로 partition
- `PrivacyScanCursorV1`을 typed cursor 그대로 저장
- note/nullifier/cursor를 transaction처럼 함께 commit
- reservation lease token과 status transition을 atomic하게 처리
- store failure 시 note를 spendable로 optimistic 처리하지 않음

### 2. production relayer service

SDK는 relayed withdraw payload 생성과 relayer submit helper만 제공합니다.
운영 relayer 서버는 host/backend 책임입니다.

서버가 해야 할 일:

- relay request 인증
- rate limit
- prepared payload validation
- latest chain block time 조회 후 `chainNowUnix` 전달
- relayer private key custody
- relayer account gas balance 관리
- tx hash/tx bytes hash/sign doc hash evidence 기록

### 3. app-level E2E

SDK unit/fixture/build 검증은 통과했습니다.
실제 앱에서는 local node/prover 또는 testnet 기준으로 아래 flow를 확인해야 합니다.

- deposit 후 scan
- app restart 후 cursor 기반 shielded balance 복구
- transfer 후 sender/recipient scan
- withdraw 후 spent note 복구
- relayed withdraw에서 final tx payer가 relayer인지 확인
- merge/zero-note 준비 tx는 user fee인지 확인
- tx hash와 failure log가 UI에서 복사 가능한지 확인

### 4. Maroo testnet query endpoint 계약

Maroo chain 내부에는 Clairveil module과 query server가 연결돼 있지만, 공개 테스트넷 문서에는 EVM RPC만
명시돼 있습니다. 아래 wallet query를 제공하는 공식 Cosmos REST/LCD 또는 대체 privacy API가 필요합니다.

- `privacy_scan`
- batch `nullifiers`
- `commitment_paths_at_root`
- `tree_state`
- audit/disclosure/circuit config와 asset registry

LCD를 공개하지 않는 운영 정책이라면 작은 point query는 EVM view/custom RPC로, cursor 기반 scan은
별도 privacy indexer API로 제공하는 contract를 확정해야 합니다.

### 5. future Clairveil contract update 대응

향후 Clairveil repo에서 proto, fixture, prover route, disclosure format이 또 바뀌면
Android는 아래 순서로 따라가면 됩니다.

1. conformance fixture를 먼저 동기화
2. public model과 validation test 갱신
3. prover JSON contract 갱신
4. Cosmos protobuf encoder 검증
5. EVM ABI adapter는 capability/version 단위로 격리
6. storage/reservation contract test 갱신

## 현재 검증 상태

통과한 검증:

```bash
./gradlew :clairveil:testDebugUnitTest :clairveil:ktlintCheck :clairveil:assembleRelease
```

fixture 비교:

```bash
diff -rq clairveil/x/privacy/client/sdk/conformance/testdata clairveil-android/clairveil/src/test/resources/conformance
```

결과:

- Android fixture와 Clairveil fixture는 동일합니다.
- ktlint 통과.
- debug unit test 통과.
- release AAR assemble 통과.
