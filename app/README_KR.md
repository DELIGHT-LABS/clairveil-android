# 샘플 지갑 실행하기

[English](README.md) · [SDK 연동 가이드](../docs/WALLET_API_KR.md)

일회용 계정만 사용하세요. 샘플은 서명기, 승인 화면, 암호화 저장소를 연결하는 예제이지 운영 지갑이 아닙니다. 일반 Gradle 빌드만으로 거래를 보내거나 기기에 키를 설치하지 않습니다.

## Cosmos 로컬 체인에서 시작하기

1. [레퍼런스 노드와 증명 서버](../docs/COSMOS_V2_LOCAL_E2E_KR.md)를 띄웁니다.
2. USB 기기를 연결하고 디버깅을 허용합니다. 여러 대면 `ANDROID_SERIAL`을 지정한 뒤 저장소 루트에서 실행합니다.

```sh
bash tools/sample-app-local.sh install
```

디버그 앱을 설치하고 포트를 연결한 뒤 비공개 개발 프로필을 가져옵니다. 앱 데이터는 지우지 않습니다. 기기 없이 설정만 확인하려면 `bash tools/sample-app-local.sh check`를, 일회용 자금으로 거래까지 테스트하려면 `bash tools/sample-app-local.sh test`를 실행하세요.

| 화면 | 확인할 내용 |
| --- | --- |
| Wallet / Notes | 입금 후 새로고침하면 노트가 발견됩니다. 확인된 잔액 0과 스캔 미완료는 다릅니다. |
| Send | 송금·일괄 송금·출금을 시도하세요. 자동 서명을 끄면 한 단계씩 승인합니다. 0원 노트 생성·합치기·분할 수수료는 사용자가 부담하고, 마지막 출금만 대납할 수 있습니다. |
| History | 거래 해시 복사, 선택적 공개(Disclosure) 확인, 미확정 거래 조회를 할 수 있습니다. 결과를 모른다고 다시 서명하지 않습니다. |
| Setup | 네트워크와 증명 서버를 확인합니다. 서버를 바꿔도 기존 인증 토큰이 따라가지 않습니다. |

자동 계획을 켜면 데모는 확인된 보조 거래를 `prepareAfterHelper`에 넘겨 다음 단계를 준비합니다. 보조 거래의 결과를 아직 확인할 수 없으면 진행을 멈추고, 이미 확인된 거래는 History에서 볼 수 있습니다. 다시 서명하거나 앱 재시작 후 자동으로 이어서 진행하지 않습니다.

## Maroo 로컬 EVM

두 Maroo 예제에서만 `$MAROO_ANDROID`를 Maroo Android 체크아웃 경로로 설정하고 아래 옵션으로 샘플을 빌드하세요. 기본 샘플은 Cosmos만으로 동작하며 배포하는 SDK AAR에는 Maroo 코드가 포함되지 않습니다.

Maroo v0.11.1 로컬 노드와 **같은 개발용 증명 파일**을 쓰는 v0.6.1 증명 서버가 필요합니다. 기기 포트를 연결하고 프로필을 생성합니다.

```sh
./gradlew :app:installDebug \
  -PclairveilSampleMarooAdapterDir="$MAROO_ANDROID/core/privacy/src/main/java/io/delightlabs/core/privacy/evm"
adb reverse tcp:1317 tcp:1317
adb reverse tcp:8545 tcp:8545
adb reverse tcp:28080 tcp:28080
node tools/maroo-wallet-profile.cjs "$LOCAL_CHAIN_DIR"
```

**Setup**에서 `.clairveil-private/maroo-wallet-profile.json`을 가져오세요. 로컬 서명 키가 들어 있는 파일입니다. **Wallet**에서 체인이 `maroo-1`이고 두 서비스가 준비됐는지 확인합니다. Alice로 입금하고 Bob에게 송금한 뒤 Bob의 노트를 새로고침해 보세요. `included_unverified`는 블록에 포함됐지만 예상한 프라이버시 이벤트를 검증하지 못했다는 뜻입니다.

## 마루 테스트넷 입금 확인

위의 Maroo 어댑터를 포함해 빌드한 뒤 **Setup → Simulate new deposit from profile**에서 새 입금 증명을 만들고 테스트넷에서 `eth_call`로 확인합니다. 서명하거나 거래를 전송하지 않습니다. 테스트 자금을 넣은 본인의 일회용 EVM 주소, 운영자가 제공한 manifest와 일치하는 검증키 네 개, 신뢰할 증명 서버 주소를 준비하세요.

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1
```

`.clairveil-private/maroo-simulation.json`을 가져오세요. `prover_token`이 필요하면 이 비공개 파일에만 넣고 소스나 앱 리소스에는 넣지 마세요. 원격 증명 서버는 HTTPS, 로컬 루프백에서만 HTTP를 사용합니다. 생성한 프로필을 공유하지 마세요. 기본 저장 위치는 Git에서 제외되며, 경로를 직접 지정할 때는 `clairveil/build/` 또는 저장소 밖의 비공개 폴더도 쓸 수 있습니다.
