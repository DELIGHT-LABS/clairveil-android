# Cosmos V2 로컬 E2E

[English](COSMOS_V2_LOCAL_E2E.md) · [샘플 지갑](../app/README_KR.md)

JVM에서 지갑 API를 로컬 Cosmos 노드와 증명 서버에 연결해 실제 증명으로 테스트합니다. 일회용 계정과 개발용 증명 파일을 사용하세요.

## 실행

[SDK 빌드 도구](DISTRIBUTION_AND_R8_KR.md#소스에서-설치하기), Node.js 18 이상, `git`, `jq`, `curl`, `lsof`가 필요합니다. `v0.6.1` 태그가 있는 Clairveil 저장소를 `../clairveil`에 두거나 `CLAIRVEIL_UPSTREAM`에 경로를 지정하세요.

SDK 저장소에서 노드와 증명 서버를 실행합니다.

```sh
bash tools/cosmos-v2-e2e.sh serve
```

처음 실행할 때는 서비스 빌드와 개발용 증명 파일 생성에 몇 분 걸릴 수 있습니다. 같은 체인을 다시 쓸 때는 증명 파일을 바꾸지 마세요. 두 서비스가 준비되면 다른 터미널에서 테스트를 실행합니다.

```sh
bash tools/cosmos-v2-e2e.sh test
```

첫 터미널에서 Ctrl+C로 서버를 종료하세요. 백그라운드 실행은 `serve` 대신 `up`을 쓰고, 끝나면 `bash tools/cosmos-v2-e2e.sh stop`으로 종료합니다.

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

`serve`, `test`, `stop`에 같은 설정을 쓰세요. 기본 포트가 사용 중이면 빈 포트를 지정합니다. 상태와 증명 파일 경로를 직접 지정할 때는 `.clairveil-private/`, `clairveil/build/`, 또는 저장소 밖 비공개 폴더의 절대 경로를 사용하세요. 키나 증명용 비공개 입력은 오류 보고에 첨부하지 마세요.

## 결과 확인

- 상태 폴더의 `endpoints.json`에 서비스 주소가 있습니다.
- 상태 폴더의 `runs/<id>/transactions.json`에서 공개 거래 해시, 높이, 가스 사용량을 확인할 수 있습니다.
- Gradle 보고서: `clairveil/build/reports/tests/cosmosV2LiveE2e/testDebugUnitTest`(HTML), `clairveil/build/test-results/cosmosV2LiveE2e/testDebugUnitTest`(XML).

입금, 송금, 일괄 송금, 출금과 응답 유실 후 복구를 확인합니다. 노트·예약에는 메모리 저장소를, 대납에는 로컬 서명기를 사용하므로 Android 영속 저장소나 원격 릴레이 검증과는 다릅니다. 자세한 항목은 [테스트 범위](VALIDATION_SUMMARY_KR.md)를 참고하세요.
