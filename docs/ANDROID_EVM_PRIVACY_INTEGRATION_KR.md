# Android EVM 연동

공통 [지갑 API](WALLET_API_KR.md)와 [EVM V2 어댑터 계약](EVM_PRECOMPILE_KR.md)을 사용합니다.
이전 V1 전용 wallet/precompile 예시는 해당 runtime 구현과 함께 제거했습니다.

인증된 deployment/network/artifact 신뢰 기준, chain-aware 앱 signer, snapshot 조회,
검토된 V2 ABI adapter, 영속 암호화 저장소·journal과 신뢰한 proving을 구성합니다.
라이브러리에 특정 테스트넷 주소나 endpoint를 넣지 않습니다.

승인할 거래를 하나씩 준비하고 scan-derived note와 명시적인 미사용 증거로 사용 가능 잔액을 계산합니다.
0-note와 합치기 거래는 유저가 부담하며 최종 withdraw만 relay로 전달할 수 있습니다.
실제 호환 V2 배포를 확인해야 하고 과거 Maroo V1 배포를 자동 지원한다고 판단하면 안 됩니다.

정확한 책임 분리·마이그레이션과 운영/live 검증 공백은 위 문서를 참고하세요.
