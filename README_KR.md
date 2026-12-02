# Clairveil Android

[English](README.md) · [지갑 연동 가이드](docs/WALLET_API_KR.md) · [전체 문서](docs/README_KR.md)

안드로이드 지갑에 보호 잔액 조회, 입금, 송금, 일괄 송금, 출금을 추가하는 SDK입니다. 키 보관과 거래 승인 화면은 기존 지갑이 맡습니다. SDK는 내 노트를 찾아 거래를 준비하고 증명을 검증한 뒤, 앱이 승인한 거래만 제출합니다.

**호환 범위:** Clairveil **v0.6.1**, 감사 규격 Suite 2, Android API 23 이상. Android 패키지 버전은 별도로 관리합니다. 공개 데이터의 증명을 검증하는 기능은 들어 있지만, 기본 비밀 연산 구현과 증명 파일은 개발용입니다. 그대로 운영 지갑에 쓰는 구성은 아닙니다.

## 처음 연동한다면

1. **라이브러리를 추가합니다.** 이 저장소 안에서는 `implementation(project(":clairveil"))`를 씁니다. 다른 프로젝트에서는 [JitPack 저장소 설정](docs/DISTRIBUTION_AND_R8_KR.md#jitpack으로-설치하기) 후 `implementation("com.github.DELIGHT-LABS:clairveil-android:v0.1.0")`을 추가하세요.
2. **보호 잔액부터 표시합니다.** 잠금을 해제한 계정으로 `ClairveilWalletReader`를 열고 `refreshBalance(asset)`를 호출합니다. 조회에는 체인 서명기나 증명 서버가 필요 없습니다. 사용 가능 잔액을 아직 모른다면 0으로 표시하지 않습니다.
3. **송금을 연결합니다.** 기존 지갑의 [Cosmos](docs/COSMOS_SDK_ADAPTER_KR.md) 또는 [EVM](docs/EVM_PRECOMPILE_KR.md) 서명기를 연결합니다. 먼저 비공개 입력을 증명 서버에 보내도 되는지 동의를 받고, 준비된 거래를 한 건씩 확인한 뒤 제출합니다.

Kotlin 코드는 [지갑 연동 가이드](docs/WALLET_API_KR.md)에서, 로컬 체인에서 직접 실행하는 방법은 [샘플 앱](app/README_KR.md)에서 볼 수 있습니다.

## 필요한 문서 찾기

| 하고 싶은 일 | 읽을 문서 |
| --- | --- |
| 앱 재시작 후 노트 복구, 결과를 모르는 거래 처리 | [저장과 복구](docs/WALLET_RECOVERY_KR.md) |
| 신뢰할 증명 서버 설정, 기기 밖으로 나가는 데이터 확인 | [증명 준비](docs/V2_PROVER_KR.md) |
| 실제 노드로 테스트, 검증된 범위 확인 | [Cosmos 로컬 테스트](docs/COSMOS_V2_LOCAL_E2E_KR.md) · [검증 범위](docs/VALIDATION_SUMMARY_KR.md) |
| SDK 수정, 프로토콜 세부 규격 확인 | [전체 문서](docs/README_KR.md) |
