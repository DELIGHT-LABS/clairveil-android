# Cosmos V2 로컬 E2E

## 범위

명시적으로 실행하는 JVM 테스트에서 실제 Android SDK wallet API를 로컬
`clairveild`와 `clairveil-proverd`에 연결합니다. 두 바이너리 모두 Clairveil v0.6.1
commit `fad307abddd0daa1c880f2e423668f5c58a0e578`로 빌드합니다.
실제 proof, 내장 JNI 검증기, SIGN_MODE_DIRECT 서명, REST 방송, 확정 영수증과 typed scan을
사용합니다. Android 화면이나 실기기 테스트는 아닙니다.

일회용 로컬 체인 계정, loopback HTTP와 명시적인 개발용 암호 구현·artifact만 사용합니다.
기존 지갑이나 외부 테스트넷을 사용하지 않고, upstream checkout도 수정하지 않습니다.
원격 서버의 응답을 신뢰 기준으로 가져오지 않습니다.

## 실행

SDK 빌드 도구, 고정 upstream과 호환되는 Go, Node.js 18 이상, `git`, `jq`, `curl`, `lsof`가 필요합니다.
기본 upstream은 형제 디렉터리의 `clairveil`입니다. 다른 경로에 해당 태그가 있다면
`CLAIRVEIL_UPSTREAM`을 지정합니다.

별도 터미널에서 실행합니다.

```sh
bash tools/cosmos-v2-e2e.sh serve
```

무시되는 E2E 빌드 디렉터리에 고정 소스를 추출하고, 노드·Prover를 빌드하며, 새 V4 genesis와
일회용 Alice/Bob/relayer 계정을 준비합니다. 출금 수신자는 매 테스트마다 새로 만드는 잔액 없는 주소입니다.

Artifact 디렉터리가 없으면 `clairveil-setup --development`를 빌드·실행하며 수 분 걸릴 수 있습니다.
기존 bundle을 지정하면 최초 네트워크 설정 생성 전에 파일 12개의 checksum을 검사합니다.
실제 proof fixture에서 생성했던 키에 manifest만 없다면 fixture의 정확한 manifest를 복원할 수 있습니다.
불완전하거나 해시가 다른 bundle은 실패하며 자동 재생성하지 않습니다.
기존 노드 genesis가 사용하는 artifact를 새로 생성하면 안 됩니다.

다른 터미널에서 테스트합니다.

```sh
bash tools/cosmos-v2-e2e.sh test
```

테스트 환경이 기록한 프로세스만 종료합니다.

```sh
bash tools/cosmos-v2-e2e.sh stop
```

일반 셸에서 `up`은 서버를 백그라운드 실행합니다. `serve`는 터미널에 연결한 채 유지하고 종료 시
서버도 내립니다. `up`은 OS 서비스 등록이나 재부팅 후 자동 실행을 설정하지 않습니다.

일반 단위 테스트에서는 E2E 패키지를 제외합니다. Live 실행은 명시적으로 활성화해야 하며,
캐시된 성공 결과를 재사용하지 않고 항상 실행합니다. Mock Prover로 대체하는 경로는 없습니다.

## 설정

| 변수 | 기본값 |
| --- | --- |
| `CLAIRVEIL_E2E_DIR` | `clairveil/build/e2e-v061` |
| `CLAIRVEIL_E2E_ARTIFACTS` | `clairveil/build/real-proof-artifacts-v061` |
| `CLAIRVEIL_E2E_RPC_PORT` | `28657` |
| `CLAIRVEIL_E2E_REST_PORT` | `29317` |
| `CLAIRVEIL_E2E_PROVER_PORT` | `28080` |
| `CLAIRVEIL_E2E_GRPC_PORT` | `29090` |
| `CLAIRVEIL_E2E_P2P_PORT` | `28656` |

노드 상태와 증명 파일은 Git이 무시하는 `.clairveil-private/` 또는 `clairveil/build/`, 아니면 저장소 밖의 비공개 폴더에 두세요.
`serve`, `test`, `stop`에 같은 변수를 지정합니다. 사용 중인 포트는 오류로 처리하고 다른 서비스를
종료하지 않습니다. 포트와 수수료·gas 설정은 테스트 호스트의 정책이지 SDK 네트워크 기본값이 아닙니다.
생성되는 `endpoints.json`에 실제 origin이 있고, `audit-config.json`은 노드 응답과 별개로 nonce,
초기 높이와 circuit identity를 고정합니다. 로컬 개인키는 소유자만 읽을 수 있는 무시된 파일에 둡니다.
이 파일과 validator 키, 전체 witness를 오류 보고에 첨부하면 안 됩니다.

## 검증 내용

- Deposit 시 원금과 설정한 수수료가 차감되며, shielded note는 scan으로만 추가됩니다.
- 실제 금액 0 deposit으로 2x2 회로용 helper note를 만듭니다.
- Transfer로 다른 지갑의 잔액이 늘고, 소비한 모든 입력은 체인 증거로 spent가 됩니다.
- Batch 한 proof·거래에서 수신 출력 두 개와 잔돈을 만들며 공개·수신자 암호화 Disclosure를 포함합니다.
  체인에 기록된 payload를 복호화해 commitment·digest와 대조합니다.
- 용량 테스트에서는 노트 하나를 16개로 나누고, 입력 16개 전부를 소비해 출력 32개를 한 거래로 만듭니다.
  32개 수신 출력 외에 잔돈이 필요한 요청은 proof 생성 전에 실패합니다.
- 직접 출금은 별도 승인한 유저 부담 helper로 exact note를 만든 뒤 실행합니다.
- Relay 출금은 수신자를 유지하고 최종 출금 수수료만 relayer에게 부과합니다. 수신자의 transparent
  잔액이 0이어도 성공하고, 노트는 relayer에게 이전되지 않습니다.
- 최종 transfer 전에 노트를 합쳐야 한다면 유저 부담 merge를 실행합니다.
- 이미 사용한 proof는 relayer 재서명 전에 거부하고, prepared handle도 재사용하지 못합니다.
- 출력 한 개씩 나누어 받은 페이지마다 reader를 새로 만들어도 부분 이벤트 checkpoint로 재개합니다.
- Version-3 row를 다시 읽으면 캐시 미사용 상태는 강등하고 spent는 유지합니다. 노트와 쌍을 이루는
  checkpoint를 복원하고 새 nullifier 조회로 genesis 재생 없이 잔액을 복구합니다.
- Proof 만료 후 승인하면 방송·수수료 차감 없이 실패하고 로컬 노트를 다시 계획할 수 있습니다.
- 실제 체인 실행은 성공했지만 응답을 잃도록 오류를 주입하면 예약을 Unknown으로 유지합니다.
  이후 scan으로 ConfirmedSpent를 복구하고 거래를 재전송하지 않습니다.
- 모듈 준비금이 deposit 합계에서 withdraw 합계를 뺀 값과 같고 불변식이 유지됩니다.

`runs/<id>/transactions.json`에 주 거래 흐름의 공개 hash·높이·실제 gas를 기록합니다.
제출 journal은 fsync하며 전체 witness나 노트 평문 없이 시도·접수를 기록합니다.
JUnit 보고서는 `clairveil/build/reports/tests/cosmosV2LiveE2e/testDebugUnitTest`,
XML 결과는 `clairveil/build/test-results/cosmosV2LiveE2e/testDebugUnitTest`에 있습니다.
매 실행 새 privacy identity와 잔액 증분을 사용해 같은 체인에서도 반복 실행할 수 있습니다.

## Root 높이

`CommitmentPathsAtRoot.snapshot_height`는 root 생성 높이이지 조회 블록 높이가 아닙니다.
빈 블록이나 출금은 root 변경 없이 체인 높이만 늘릴 수 있습니다. SDK는 고정한 블록에서 tree를 읽고,
그 root를 `snapshotHeight = 0`, `stateHeight = 고정 블록`으로 조회한 뒤 root·leaf count·metadata
높이 범위·경로를 검사합니다. Custom adapter도 두 높이를 구분하고 블록 높이 헤더를 준수해야 합니다.

## 검증 경계

노트·예약 저장소는 in-memory reference입니다. Row·checkpoint 재구성과 영속 공개 journal은
검증하지만 Room/SQLCipher, 프로세스 간 DB transaction이나 실제 Android 프로세스 종료를 검증하지는 않습니다.
입력 16개·출력 32개 테스트는 정확성 검증이지 처리량 벤치마크는 아닙니다.
Relay는 별도 로컬 signer가 검증된 handoff 객체를 제출하는 방식이며, 인증된 네트워크 relay 서버가 아닙니다.
운영 setup 승인, native 비밀 메모리 보강, EVM 배포 연동과 실기기·minified 실행 검증은 별도입니다.
