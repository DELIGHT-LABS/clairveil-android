# V2 거래

[English](V2_TRANSACTIONS.md) · [지갑 연동](WALLET_API_KR.md)

지갑은 승인 한 번에 거래 하나를 준비합니다. Cosmos와 EVM은 노트 선택, 예약, 증명 검증을 공통으로 사용합니다.

## 공통 흐름

`ClairveilWallet`은 미사용으로 확인된 노트를 고르고, 하나의 루트로 경로를 검증해 입력을 한꺼번에
예약합니다. 요청한 결제와 공개 설정에 맞는 증명을 기기에서 검증합니다. 증명 서버에 비공개 입력을
보내기 전에 사용자 동의를 받으세요. 체인별 `ClairveilV2Submitter`는 검증된 거래 내용과 제출 기록용
콜백을 받습니다.

## 메시지 결합

Cosmos는 `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer`, `MsgBatchTransfer`만 사용합니다.
Creator는 실제 signer입니다. Deposit principal은 creator와 같아야 하고, withdraw 수신자는 proof principal로
고정하되 relayer가 creator가 될 수 있습니다. 금액·자산·nullifier·출력·audit authorization을 덮어쓰지 않습니다.
EVM도 검토된 [배포별 V2 adapter](EVM_PRECOMPILE_KR.md)로 같은 규칙을 적용합니다.

## Lifecycle

1. 준비한 거래를 한 건씩 검토하고 승인합니다. 널리파이어 응답이 없거나 요청과 다르거나 중복되거나
   조회에 실패했다면 소비할 수 없습니다. 확인 직후 다른 기기가 먼저 소비할 수 있습니다.
2. 전송 전에 예상 서명 거래 해시를, 영수증 조회 전에 노드의 접수를 저장합니다. 제출 구현은 접수
   응답이 아니라 일치하는 거래가 블록에 포함되어 성공했다는 결과를 반환해야 합니다.
3. 스캔과 널리파이어로 노트와 예약을 대조합니다. 영수증만으로 노트를 반영하지 않습니다.
   전송 결과를 모르면 예약을 유지하고 다시 서명하는 대신 원래 해시로 조회하세요. 재시작 시에는
   제출 기록을 복원하며, 준비 객체를 다시 사용하지 않습니다.

## Helper와 Relay

`prepareTransferStep`과 `prepareWithdrawStep`은 거래 한 건을 준비합니다. 금액이 0인 노트 생성, 노트 병합,
정확한 금액의 자기 송금 수수료는 사용자가 냅니다. 보조 거래가 확정되면 `prepareAfterHelper`로
[다음 단계를 별도 승인용으로 준비합니다](WALLET_REFRESH_KR.md#한-번에-한-거래만-승인하기).
일괄 송금은 증명 한 건을 쓰며 여러 송금으로 대체하지 않습니다.

릴레이용으로 준비한 최종 출금만 `handoff()`할 수 있습니다. 수신자는 바뀌지 않으며, 인계하면
기기에서 제출하거나 취소할 수 없습니다. 인증된 릴레이 서비스에는 노트가 아닌 증명을 보내세요.

## 영속 저장

`ClairveilStorage`에는 노트·체크포인트를 함께 저장하는 저장소, 지속적인 예약 기록, 비공개 조회 인덱스
키와 제출 기록이 필요합니다. 같은 거래에 속한 입력 예약만 한꺼번에 변경하세요.
`AuditReservationBinding`에는 공개 네트워크·키·에포크·매니페스트·만료 정보만 기록합니다.
페이로드 해시는 제출 기록에서 증명 파일과 PI23을 식별하는 값이지 체인 거래 해시가 아닙니다.
[저장과 복구](WALLET_RECOVERY_KR.md)를 참고하세요.
