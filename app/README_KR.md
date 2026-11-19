# Clairveil SDK 샘플

배포하지 않는 안드로이드 앱으로, 레퍼런스 Cosmos V2 로컬넷에서 지갑 연동을 확인하는 예제입니다. SDK는
검증된 거래 한 건을 준비하고, 앱이 승인·개발용 서명·암호화 저장·제출 기록을 담당합니다. 실제 지갑을 가져오거나
이 예제의 키·개발용 회로 파일·앱 내부 릴레이어를 운영에 사용하지 마세요.

## 실기기 실행

[로컬 노드와 신뢰할 Prover](../docs/COSMOS_V2_LOCAL_E2E_KR.md)를 시작합니다. 두 번째 터미널에서 USB 디버깅을 켠
기기를 연결하고 기기에 표시되는 권한 요청을 승인하세요. 여러 기기가 연결되어 있으면 `ANDROID_SERIAL`로 명시합니다.

```sh
# 선택: 기기 없이 실제 프로필·서명 계정·네트워크 신뢰 기준·Prover를 읽기 전용으로 검증합니다.
bash tools/sample-app-local.sh check
bash tools/sample-app-local.sh install
# 선택: 로컬 체인의 테스트 자금으로 실제 거래를 방송합니다.
bash tools/sample-app-local.sh test
```

스크립트는 앱 데이터를 지우지 않고 디버그 APK를 설치하며, `adb reverse`로 두 포트를 연결하고 개발 프로필을
앱 전용 경로에 전달합니다. 프로필에는 **로컬 서명 키가 들어 있으므로 공유하면 안 됩니다.** 앱은 가져오기가
성공하면 프로필을 Android Keystore로 암호화해 보관합니다. 일반 빌드는 기기에 설치하거나 거래를 방송하지 않습니다.

| 화면 | 확인할 내용 |
| --- | --- |
| Wallet | 일반 체인 잔액, `refreshBalance`의 쉴디드 가용액, 모듈 준비금, 스캔 커서를 대조합니다. 스캔 미완료·사용 여부 미확인은 실제 0과 구분하고 새로고침하면 저장된 커서부터 이어갑니다. |
| Send | 입금·전송·배치·출금을 실행합니다. 릴레이 출금은 별도 계정이 최종 거래 수수료를 냅니다. |
| Notes | 복구한 노트의 사용 여부와 예약 상태를 확인합니다. 처음부터 다시 스캔해도 예약과 제출 기록은 유지합니다. |
| History | 거래 해시를 복사하고 공개·수신자 암호화·본인 열람용 Disclosure를 검증합니다. |
| Setup | 신뢰 기준과 REST·Prover 주소를 확인합니다. Prover 주소가 바뀌면 기존 인증 토큰을 전달하지 않습니다. |

**Auto-plan을 끄면** 한 단계만 실행합니다. 켜면 거래 확정과 재스캔 후 다음 단계를 준비합니다. **Auto-sign을 끄면**
각 단계마다 승인하며, 켜면 처음 확인한 요청과 만료 시간 안에서 최대 32건까지 서명합니다. 0 노트 생성·병합·분할은
항상 사용자 부담이고 릴레이어는 최종 출금만 부담합니다. 방송 결과가 불분명하면 해시와 스캔으로 대조하며 자동 재서명하지 않습니다.

실기기 테스트는 앱의 지갑 흐름과 Android Keystore·SQLite 저장을 대상으로 하며 [호스트에서 실행하는 실제 체인 E2E](../docs/COSMOS_V2_LOCAL_E2E_KR.md)와 별개입니다.
예제의 암호화 파티션은 최대 16 MiB입니다. 운영 지갑은 SDK의 원자적 저장 계약을 지키는 인덱스 기반 저장소가 적합합니다.

## 마루 로컬 지갑에서 전송과 노트 확인

Mac에서 `bash tools/maroo-local.sh`를 실행합니다. 처음 실행할 때 인접한 `../maroo`에서 v0.11.1 소스를 찾고, 해당 커밋이 없으면 공식 저장소에서 릴리스를 내려받습니다. 다른 로컬 체크아웃을 사용하려면 `MAROO_SOURCE_DIR=/path/to/maroo bash tools/maroo-local.sh`를 실행합니다. 이후 실행에서는 빌드 디렉터리에 준비된 소스를 재사용합니다.

런처는 `maroo-1`의 블록 높이가 0보다 큰지, EVM 체인 ID가 815인지 확인합니다. 프라이버시 REST의 네트워크 nonce와 초기 높이가 로컬 제네시스와 일치하고 프로버의 audit-field 경로도 준비되면 `READY`를 표시합니다. USB 디버깅을 허용한 Android 기기를 연결한 뒤 다른 터미널에서 실행합니다.

```sh
bash tools/maroo-wallet-device.sh <기기_시리얼>
```

스크립트는 디버그 앱을 설치하고 REST, EVM, 프로버의 포트를 연결합니다. 앱은 로컬 제네시스와 일치하는 검증키 및 개발 계정을 앱 전용 저장소에서 한 번 읽습니다. Wallet에 `maroo-1`, `Node: connected`, `Prover: ready`가 표시되면 시작할 수 있습니다.

1. **Wallet**에서 Alice를 고릅니다. **Send → Deposit → Base units**에서 `10`을 입력하고 준비와 서명을 승인합니다. **Notes**에서 `10 aokrw`와 `VERIFIED_UNSPENT`를 확인합니다.
2. **Send → Transfer → Base units**에서 `3`을 입력합니다. Alice로 **Fill development address**를 누르면 Bob의 보호 주소가 채워집니다. Auto-plan을 켜 두고 각 단계에 서명합니다. 입력 노트가 한 장이면 SDK가 먼저 금액 0인 보조 노트를 만들 수 있습니다.
3. **Wallet**의 계정을 Bob으로 바꾸고 **Refresh & scan → Notes**에서 `3 aokrw` 노트를 확인합니다. Alice는 입력 노트를 사용하고 거스름돈을 받습니다. **History**에는 확정된 각 단계의 EVM 거래 해시와 블록 높이가 표시됩니다.

**History**의 `confirmed`는 영수증과 예상 프라이버시 이벤트가 일치한다는 뜻입니다. `included_unverified`는 체인에서 거래를 찾았지만 예상 이벤트를 확인할 수 없다는 뜻입니다. 이전 버전에서 만든 거래도 계정을 새로고침하면 이 상태로 표시될 수 있습니다. 체인에서 실패한 거래는 `failed_on_chain`으로 표시됩니다. 직접 제출한 거래의 입력 예약은 해당 거래 해시가 일치하고 실패 블록 높이 또는 그 이후에 모든 입력이 미사용으로 확인되면 풀립니다.

같은 시나리오를 실기기에서 자동 실행하려면 설치 명령 끝에 `--test-transfer`를 붙입니다. 실행할 때마다 Alice가 로컬 자금 10 aokrw를 입금하고 Bob에게 3 aokrw를 보냅니다. 테스트는 두 계정의 잔액 변화, 거래 확정 높이, Bob의 새 미사용 노트를 확인합니다.

## 마루 테스트넷 입금 확인

**Setup → Replay confirmed 50 tOKRW deposit**은 프로필 없이 실행할 수 있습니다. 앱은 공개 거래의 호출 데이터 해시를 대조하고
원래 발신자·금액·가스 한도로 거래 직전 블록 22,691,116에서 `eth_call`을 수행합니다. 성공하면 화면에 해당 블록 번호가 표시됩니다.
이는 2026-11-07에 확정된 입금 재현입니다. [공개 거래](https://explorer-testnet.maroo.io/blockscout/api/v2/transactions/0xa5a31130d2abc491cff263887ca7687a99a629a7e8974da36e532e151dc26782)

**Setup → Simulate new deposit from profile**은 일회용 노트를 만들어 현재 상태에서 새 입금을 시뮬레이션합니다. 다음 자료가 필요합니다.

- 운영자가 제공한 `privacy_zk_manifest.json`과 같은 설정으로 생성된 네 회로의 `*_vk.bin`
- 그 설정의 proving key와 회로를 구동하고 `/readyz`와 `/v2/prover/audit-field`를 제공하는 신뢰할 프로버. 원격은 HTTPS, 직접 구동하는 개발용 프로버는 HTTP 루프백도 지원합니다.
- 시뮬레이션할 공개 EVM 주소와 atokrw 단위 정수 금액. 양수 금액은 해당 주소의 테스트넷 잔액 범위여야 합니다.

다음 명령은 위 파일에서 가져오기용 JSON을 만듭니다. 예시는 금액 1 atokrw입니다.

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1 maroo-simulation.json
```

필요한 경우 프로필에 선택 필드 `prover_token`을 추가합니다. 앱에서 파일을 선택하면 마루 배포에 고정된 네 검증키 해시를 검사합니다.
화면에 표시된 프로버와 금액을 확인한 뒤 진행하면 앱이 일회용 노트의 비공개 증명 입력을 해당 프로버에 보냅니다.
앱은 반환된 증명을 로컬에서 Groth16으로 검증한 뒤 실제 송신자·금액으로 `eth_call`을 수행합니다. 두 버튼 모두 서명이나 자금 이동 없이 실행됩니다.

2026-11-18 확인 기준 공개 노드의 `manifest_available` 값은 `false`였습니다. 로컬넷에서 새로 만든 키는 테스트넷에 고정된 키와 다릅니다.
[마루 회로 설정](https://api-testnet.maroo.io/clairveil/privacy/v1/circuit_config) · [배포 ABI 0.1.0](https://app.unpkg.com/@maroo-chain/contracts@0.1.0/files/dist/abi/precompiles/privacy/IPrivacy.js)
