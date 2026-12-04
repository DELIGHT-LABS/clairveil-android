# 샘플 지갑 실행하기

[English](README.md) · [SDK 연동 가이드](../docs/WALLET_API_KR.md)

일회용 테스트 계정만 사용하세요.

## Cosmos 로컬 체인에서 시작하기

[로컬 노드와 증명 서버](../docs/COSMOS_V2_LOCAL_E2E_KR.md)를 실행한 뒤 USB 기기를 연결하고 디버깅을 허용합니다. 여러 대면 `ANDROID_SERIAL`을 지정하세요. 저장소 루트에서 실행합니다.

```sh
bash tools/sample-app-local.sh install
```

앱을 설치하고 포트를 연결한 뒤 개발 프로필을 가져옵니다. 기기 없이 설정을 확인하려면 `bash tools/sample-app-local.sh check`를, 일회용 자금으로 거래를 테스트하려면 `bash tools/sample-app-local.sh test`를 실행하세요.

입금한 뒤 **Wallet / Notes**에서 새로고침합니다. **Send**에서는 **Auto-sign**을 끄고 거래를 한 건씩 승인하세요. 미확정 거래는 **History**에서 조회하고 결과가 확인될 때까지 다시 서명하지 마세요. 준비 거래의 효과를 확인하지 못하면 샘플은 멈추고, 앱을 다시 열어도 자동으로 이어서 진행하지 않습니다.

## Maroo 로컬 EVM

Maroo v0.11.1 로컬 노드와 Clairveil v0.6.1 증명 서버에 같은 개발용 증명 파일을 사용하세요. `MAROO_ANDROID`에는 Maroo Android 저장소, `LOCAL_CHAIN_DIR`에는 로컬 체인 경로를 지정합니다.

```sh
./gradlew :app:installDebug \
  -PclairveilSampleMarooAdapterDir="$MAROO_ANDROID/core/privacy/src/main/java/io/delightlabs/core/privacy/evm"
adb reverse tcp:1317 tcp:1317
adb reverse tcp:8545 tcp:8545
adb reverse tcp:28080 tcp:28080
node tools/maroo-wallet-profile.cjs "$LOCAL_CHAIN_DIR"
```

**Setup**에서 `.clairveil-private/maroo-wallet-profile.json`을 가져옵니다. 로컬 서명 키가 들어 있으니 공유하지 마세요. **Wallet**에서 체인이 `maroo-1`이고 노드와 증명 서버가 준비됐는지 확인합니다. Alice로 입금하고 Bob에게 송금한 뒤 Bob의 노트를 새로고침하세요. `included_unverified`는 블록에 포함됐지만 예상한 프라이버시 이벤트를 확인하지 못했다는 뜻입니다.

## 마루 테스트넷 입금 확인

위와 같은 옵션으로 Maroo 어댑터를 포함해 빌드하세요. 테스트 자금을 넣은 일회용 EVM 주소, 운영자가 제공한 manifest와 일치하는 검증키 네 개, 신뢰할 증명 서버를 준비합니다.

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1
```

**Setup → Simulate new deposit from profile**에서 `.clairveil-private/maroo-simulation.json`을 선택합니다. 서명이나 전송 없이 `eth_call`로 새 입금 증명을 확인합니다. 원격 증명 서버는 HTTPS를 사용하세요. `prover_token`은 필요할 때만 비공개 프로필에 추가하고, 파일을 커밋하거나 공유하지 마세요.
