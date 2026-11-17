# 패키지 구조

| 패키지 | 책임 |
| --- | --- |
| core.account / amount / asset / encoding / types | Identity, 정규 키·주소, uint128과 공통 인코딩 |
| core.note.v2 / disclosure.v2 / audit.v2 | 현재 note·사용자/self-view Disclosure·감사 암호 계약 |
| core.proof.v2 / transaction.v2 | Immutable intent, PI23, 공개 출력 effect와 일회용 준비 |
| core.scan / runtime / query / merkle / planning | Typed scan 검증, 인증 runtime, 조회, 경로와 순수 선택 |
| query.rest / runtime | REST 어댑터와 신뢰 runtime 조립 |
| storage | 범위가 고정된 V2 원자 checkpoint 저장소와 version-3 row codec |
| reservation | 영속 다중 입력 lifecycle과 대조 |
| prover.v2 / prover.v2.gnark | Witness/Prover 계약과 실제 내장 검증 |
| operation.v2 | 체인 독립 V2 예약 spend lifecycle |
| wallet | 앱 진입점·설정과 내부 조립 helper |
| cosmos.transaction.v2 | Cosmos V2 메시지와 제출 |
| evm.transaction.v2 | 명시적 downstream V2 ABI port와 검증된 EVM 제출 |

Production 파일 하나에 이름 있는 최상위 타입 하나만 두도록 검사합니다.
Feature service는 facade에 역의존하지 않고, legacy privacy 실행 트리를 병존시키지 않습니다.
Ethereum EIP-155 legacy transaction signer는 유효한 Ethereum 거래 형식이며 Clairveil V1 writer가 아닙니다.

[모듈 경계](MODULE_DESIGN_KR.md), [지갑 연동](WALLET_API_KR.md)을 참고하세요.
