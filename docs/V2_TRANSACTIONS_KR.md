# V2 거래

기준은 Clairveil v0.6.1, commit `fad307abddd0daa1c880f2e423668f5c58a0e578`입니다.
실행 경로는 V2 하나입니다. 앱에서 계층을 직접 조립하기보다 [지갑 연동](WALLET_API_KR.md)부터 참고하세요.

## 공통 흐름

`ClairveilWallet`은 검증된 미사용 입력 선택, 동일 root/snapshot 경로 조회, note·Disclosure 구성,
immutable audit intent/PI23 생성, 입력 전체 원자 예약, 신뢰 Prover 호출과 내장 검증을 담당합니다.
Backend의 출력은 원래 결제·Disclosure 요청과 일치해야 합니다.
Blinding·witness·preparation은 시도 후 닫고 공개 effect만 immutable 상태로 남깁니다.

`ClairveilV2OperationPreparer`는 공통 저수준 spend lifecycle이지 또 다른 앱용 planner가 아닙니다.
`ClairveilV2Submitter`는 검증 완료 effect와 제출 observer만 받습니다.
앱이 Cosmos/EVM별 witness·예약 흐름을 따로 만들지 않습니다.

## 메시지 결합

Cosmos는 `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer`, `MsgBatchTransfer`만 사용합니다.
Creator는 실제 signer입니다. Deposit principal은 creator와 같아야 하고, withdraw 수신자는 proof principal로
고정하되 relayer가 creator가 될 수 있습니다. 금액·자산·nullifier·출력·audit authorization을 덮어쓰지 않습니다.
EVM도 검토된 [배포별 V2 adapter](EVM_PRECOMPILE_KR.md)로 같은 규칙을 적용합니다.

Fee/gas, nonce 조정, 승인 UI와 custody는 앱 책임입니다.
Wire fixture는 Go 메시지 네 종류와 Cosmos 전체 서명 frame을 정확히 비교합니다.
실제 Groth16 proof 검증은 합성 codec/lifecycle frame 테스트와 별도로 수행합니다.

## Lifecycle

```text
신뢰 runtime + 명시적 미사용 증거 + snapshot 경로
  -> 입력 전체 원자 Reserved / Proving
  -> witness + 단일 신뢰 Prover + 응답 결합 + 로컬 Groth16 검증
  -> 미사용/namespace 재확인 -> 원자 ProofReady
  -> 이 거래 하나에 대한 앱 승인
  -> signer/chain/만료/namespace/미사용 재확인
  -> 서명 바이트 식별 정보와 예상 tx hash 영속 기록
  -> 외부 방송 한 번 -> 영수증 조회 전 접수 영속 기록
  -> 일치하는 확정 성공 영수증
  -> scan/nullifier 대조 -> ConfirmedSpent
```

누락·추가·중복·unknown·조회 실패는 사용 허가가 아닙니다.
사전 조회 후 포함 전 상태가 바뀔 수 있으므로 체인은 최종 실행에서도 다시 검증합니다.

방송 전 실패와 외부 결과 불확실 상태는 다릅니다. Lease/owner/token을 확인한 operation 전이로 다른 worker의
노트를 해제하거나 입력 중 일부만 전이시키면 안 됩니다.
불확실한 방송은 거래 식별 정보를 보존하고 retry를 막습니다. 재시작은 증거를 복원할 뿐 이전 handle을 복원하지 않습니다.
성공만으로 로컬 note를 만들거나 spent로 표시하지 않습니다.

## Helper와 Relay

`prepareTransferStep`/`prepareWithdrawStep`은 한 action만 반환합니다.
0-note deposit, self-merge, exact-note self-transfer는 유저 부담이고 SDK가 auto-sign loop를 실행하지 않습니다.
확정 후 scan하고 다음 단계를 명시적으로 준비합니다. Batch는 제한된 단일 proof이며 여러 transfer로 대체하지 않습니다.

Relay로 준비한 최종 withdraw만 `handoff()`를 허용합니다. 신선도를 재확인하고 외부 전달을 기록한 뒤
로컬 제출·취소 권한을 소모합니다. 수신자를 유지하며 fee payer에게 note를 전송하지 않습니다.
인증된 relay 서비스와 신뢰하지 않는 요청 import는 서비스 연동의 책임입니다.

## 영속 저장

기본 구성의 `ClairveilStorage`는 원자 note/checkpoint 저장소, 영속 reservation 저장소,
지속되는 비공개 lookup-index key와 영속 제출 observer를 받습니다.
[지갑 계약](WALLET_API_KR.md)을 참고하세요.
`AuditReservationBinding`에는 복구용 공개 network/key/epoch/manifest/expiry만 기록하고 비밀은 넣지 않습니다.
Payload hash는 artifact와 PI23의 Android journal 식별자이지 체인 tx hash가 아닙니다.

중단 상태에서도 읽기 복구는 가능합니다. 노드의 `manifest_available`은 독립적으로 검증한 로컬 V2 artifact를
막는 조건이 아닙니다. V1 state는 별도 격리하고 자동 이행하지 않습니다.
