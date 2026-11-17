# 아키텍처

## 책임 분리

```text
앱 지갑
  키 보관 / 승인 / 암호화 DB / 영속 journal / fee 정책 / relay 서비스
       |
Cosmos client 또는 EVM client
       |
ClairveilWallet (ClairveilWalletReader도 구현)
  refreshBalance / 한 거래 준비
       |
공통 V2 runtime + scan + 입력 선택 + 예약 + proof 준비
       |
신뢰한 비밀 연산 backend -> 단일 신뢰 Prover -> 내장 Groth16 검증
       |
검증 완료 immutable 공개 effect
       |
Cosmos V2 submitter 또는 검토된 EVM V2 ABI submitter
       |
앱 체인 signer -> 시도 영속 기록 -> 방송 -> 접수 영속 기록
       |
검증된 scan/nullifier 증거 -> 예약 대조
```

이 라이브러리는 지갑용 SDK입니다. DApp, custody daemon, DB 제품이나 범용 체인 지갑이 아닙니다.
조회 화면은 `ClairveilWalletReader.open`으로 signer·Prover·ABI 없이 같은 스캔 로직에 연결합니다. 정밀 제어용 `synchronize`와 `inventory`도 유지합니다. 준비된 거래 기록과 서명 후 실제 방송 시도 기록은 구분합니다.
백그라운드 서명, 특정 endpoint, 기본 chain ID, relay 서버나 자동 거래 반복을 제공하지 않습니다.

## 계층

- `core`: 현재 note·amount·address·Disclosure·audit 규격과 공개 proof 계약.
- `query`: 읽기 계약, REST decoder와 인증된 runtime 로딩.
- `storage`: V2 scan/checkpoint 원자 저장 계약과 엄격한 version-3 평문 row codec. 암호화는 앱 책임.
- `reservation`: 입력 전체 원자 lifecycle, lease, 방송 식별 정보와 보수적인 복구.
- `prover`: 정확한 witness/HTTP 계약, 독립 artifact 신뢰 기준과 native 공개 proof 검증.
- `operation`: 공통 V2 proof-ready·제출·handoff lifecycle.
- `wallet`: 앱 API와 내부 조립·선택. 체인 어댑터마다 planner를 따로 두지 않음.
- `cosmos` / `evm`: 체인별 인코딩·simulation·서명·영수증 계약만 담당.

실행 경로는 V2 하나입니다. V1 writer·codec·proof route와 이벤트·로그 scan fallback을 제거했습니다.
현재 해시 도메인·커서·회로 ID의 버전 표기는 v0.6.1 프로토콜 바이트 그대로 유지합니다.

## 안전 경계

조회 성공은 설정한 신뢰 provider의 증거이지 light-client 증명이 아닙니다.
Runtime은 chain/genesis/circuit identity, 감사 키 일정·소유 증명을 대조합니다.
Spend 준비는 고정 snapshot의 미사용 상태·경로를 확인하고 입력 전체를 원자 예약하며 effect를 고정한 뒤
witness를 구성하고, 독립적으로 고정한 VK와 PI23으로 반환 proof를 로컬 검증합니다.
중단·만료·키 교체·namespace 변경은 중간 단계와 제출 직전에도 재확인합니다.

비밀 연산 backend가 요청과 다른 금액·자산·수신자·memo나 Disclosure 정책을 반환해도 그대로 사용하지 않습니다.
내장 verifier JNI에는 공개 VK·공개 witness·proof만 전달합니다.
개발용 JVM 비밀 연산 backend는 constant-time 구현이 아니며 자동 기본값으로 선택하지 않습니다.

각 handle은 한 거래입니다. Helper는 유저 signer를 쓰고 최종 withdraw만 relay handoff를 허용합니다.
방송 전 서명 바이트 식별 정보·예상 hash를, 영수증 조회 전 접수를 영속 기록합니다.
결과가 불확실하면 대조 전까지 예약을 유지합니다. 영수증만으로 로컬 note를 추가하거나 spent로 바꾸지 않습니다.

## 앱 API

[지갑 연동](WALLET_API_KR.md)의 `client.wallet(...)`, `synchronize()`,
`prepare*()`, 내용 확인·승인, `submit()` 또는 `discard()`가 기본 흐름입니다.
저수준 port는 유지하지만 일반 API의 필수 로컬 검증을 생략하는 설정을 추가하지 않습니다.

## 모듈과 상태

현재 단일 모듈/AAR를 유지하고 `verifySdkBoundaries`로 공통 소스와 각 체인을 독립 컴파일합니다.
Core는 wallet/prover/체인에 의존하지 않고, 한 체인이 다른 체인에 의존하지 않습니다.
추후 경계를 모듈로 옮기더라도 앱의 사용 흐름은 유지할 수 있습니다.

Cosmos V2 인코더는 구현되어 있습니다. EVM은 인증된 downstream V2 ABI adapter가 필요하며 V1 ABI를 재사용하지 않습니다.
운영용 private-memory/native 연산, 실제 chain/Prover E2E와 relay 서비스는 별도 작업입니다.
[검증](VALIDATION_SUMMARY_KR.md)은 실제 proof, lifecycle mock과 live 증거를 구분합니다.
