# 문서 안내

[English](README.md) · [SDK 소개](../README_KR.md)

지갑에 처음 붙인다면 [지갑 연동 가이드](WALLET_API_KR.md)부터 읽으세요. 나머지는 순서대로 읽을 필요 없이 지금 필요한 주제만 보면 됩니다.

| 하고 싶은 일 | 문서 |
| --- | --- |
| 다른 앱에서 SDK 설치, AAR 배포, R8 설정 | [배포와 R8](DISTRIBUTION_AND_R8_KR.md) |
| 계정 연결, 잔액 표시, 송금·출금 승인 | [지갑 연동](WALLET_API_KR.md) |
| 노트 저장, 중복 사용 방지, 재시작 후 복구, 기존 데이터 이전 | [저장과 복구](WALLET_RECOVERY_KR.md) |
| 기존 체인 서명기 연결 | [Cosmos](COSMOS_SDK_ADAPTER_KR.md) · [EVM](EVM_PRECOMPILE_KR.md) |
| 직접 실행하고 테스트 결과 해석 | [샘플 앱](../app/README_KR.md) · [Cosmos 로컬 E2E](COSMOS_V2_LOCAL_E2E_KR.md) · [검증 범위](VALIDATION_SUMMARY_KR.md) |

### 세부 규격

| 궁금한 점 | 문서 |
| --- | --- |
| 금액 단위는 무엇이고, 입력과 잔돈은 거래에 어떻게 묶이나요? | [금액](AMOUNTS_KR.md) · [거래](V2_TRANSACTIONS_KR.md) |
| 내 노트를 어떻게 찾고 사용 여부는 어떻게 확인하나요? | [노드 조회와 노트 스캔](V2_RUNTIME_AND_SCAN_KR.md) |
| 무엇을 암호화하고 누가 읽을 수 있나요? | [노트·감사·선택적 공개](V2_NOTES_AUDIT_DISCLOSURE_KR.md) |
| 증명 서버에 무엇을 보내고 기기에서 무엇을 검증하나요? | [증명 서버 규격](V2_PROVER_KR.md) · [네이티브 증명 검증](NATIVE_PROOF_VERIFICATION_KR.md) |

### SDK를 수정한다면

[아키텍처](ARCHITECTURE_KR.md)는 책임 분담, [패키지 구성](PACKAGE_LAYOUT_KR.md)은 코드 위치, [모듈 경계](MODULE_DESIGN_KR.md)는 향후 모듈 분리 기준을 설명합니다. [보안 메모리](SECURE_MEMORY_FUTURE_WORK_KR.md)는 앞으로 할 일이지, 배포된 기능이 아닙니다. [v0.4.0 작업 분담](REMAINING_WORK_SPLIT_KR.md)은 과거 기록입니다.
