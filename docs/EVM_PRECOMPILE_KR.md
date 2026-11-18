# EVM V2 어댑터

Clairveil은 공통 V2 proof/effect 계약을 정의하지만 모든 체인에 배포된 공통 EVM V2 ABI를 정의하지 않습니다.
Precompile은 체인이 특정 주소에서 제공하는 실행 기능입니다. 일반 빈 주소는 privacy 모듈이 아닙니다.
LCD 응답이나 transaction hash만으로 지원 여부를 판단하지 않습니다.

`ClairveilEvmClient(deployment, rpc, signer, abi, queries)`는 Cosmos와 같은 wallet API를 반환합니다.
SDK는 `EvmV2Submitter`를 제공하고 배포 담당자는 검토된 `EvmV2AbiAdapter`를 제공합니다.

- 인증된 배포 설정과 일치하는 ABI identity.
- 공개 effect를 덮어쓰지 않는 정확한 `VerifiedAuditProof` 인코딩.
- 정확한 simulation 반환값 검사.
- 성공 영수증과 해당 배포의 proof/effect 이벤트 결합 검사.

예전 Solidity tuple로 V2 ABI를 추측하지 않으며 제거한 V1 precompile 코드를 fallback으로 쓰지 않습니다.
마루 테스트넷의 직접 호출은 샘플의 `MarooPrivacyAbi`가 `@maroo-chain/contracts@0.1.0` 기준으로 인코딩합니다.
[샘플 실행 안내](../app/README_KR.md#마루-테스트넷-입금-확인)에서 확정 입금 재현과 새 증명 시뮬레이션을 실행할 수 있습니다.

SDK는 RPC/signer chain ID, 신뢰 privacy chain identity, signer 변경, 오래된 runtime·만료,
미사용 증거, destination과 value를 확인합니다. Native deposit의 value는 proof의 금액·자산·principal과
일치해야 하고 다른 privacy call은 value=0입니다. Helper는 유저 signer를 사용하며 relayer handoff를
허용하지 않습니다. 최종 withdraw만 relay가 가능하고 수신자와 gas payer는 별개입니다.

동일한 sender/value/calldata를 simulation한 뒤 서명합니다. 서명 거래의 Keccak-256 hash와 접수를 대조하고
영수증 조회 전 접수를 영속 기록합니다. Sender/destination이 맞는 성공 영수증도 필수입니다.
Nonce·gas 정책·서명 구현은 chain-aware 앱 signer가 제공합니다.
ABI adapter는 신뢰한 연동 코드이며 임의 DApp JSON으로 선택하는 기능이 아닙니다.

Typed note scan과 audit runtime은 구성한 공통 조회 API를 사용합니다. 일부 query URL의 v1 표기는 유지되지만
V1 이벤트·로그 scan fallback은 없습니다. [지갑 연동](WALLET_API_KR.md)·[검증](VALIDATION_SUMMARY_KR.md)을 참고하세요.
