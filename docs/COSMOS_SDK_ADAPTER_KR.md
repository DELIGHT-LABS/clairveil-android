# Cosmos 서명과 제출

[English](COSMOS_SDK_ADAPTER.md) · [지갑 연동](WALLET_API_KR.md)

지갑의 서명기를 `ClairveilCosmosClient`에 연결합니다. REST 주소, 체인 ID, 주소 접두사, 자산 단위, 수수료와 가스 한도는 앱에서 지정합니다.

```kotlin
val config = ClairveilCosmosConfig(
    restEndpoint = configuredRestOrigin,
    chainId = authenticatedChainId,
    accountPrefix = configuredPrefix,
    denom = configuredDenom,
    feeAmount = hostFee,
    gasLimit = hostGasLimit
)
val client = ClairveilCosmosClient(config, existingWalletSigner)
val wallet = client.wallet(network, material, storage, proving)
```

## 서명

서명기는 계정 주소, 압축된 secp256k1 공개키, `SIGN_MODE_DIRECT` 서명을 제공합니다. SDK는 검증된 거래 내용을 `/clairveil.privacy.v2`의 `MsgDeposit`, `MsgTransfer`, `MsgBatchTransfer`, `MsgWithdraw` 중 하나로 인코딩합니다. 네 거래 모두 증명이 필요합니다.

입금할 때는 증명에 지정된 금액을 내는 계정이 직접 서명합니다. 출금할 때는 증명이 수신자·금액·자산을 고정하며, 최종 출금 거래에 한해 릴레이어가 서명하고 수수료를 낼 수 있습니다.

## 전송과 확정

어댑터는 서명 전후에 네트워크, 활성 감사 키, 만료 시각, 입력 노트의 사용 여부를 확인합니다. 노드가 반환한 접수 해시와 서명한 `TxRaw`의 SHA-256을 대조하고 **영수증 조회 전에** 기록합니다. 같은 거래가 양수 높이의 블록에 포함되고 `code = 0`이어야 성공입니다. 응답이 끊기면 다시 서명하지 말고 기록한 해시로 결과를 확인하세요.

`ClairveilCosmosApi`를 직접 구현한다면 블록 높이를 고정한 요청과 거래 접수 콜백을 지원해야 합니다. 조회 경로의 `/clairveil/privacy/v1` 접두사는 V2 거래 형식과 별개입니다. [조회 규격](V2_RUNTIME_AND_SCAN_KR.md) · [로컬 노드 실행](COSMOS_V2_LOCAL_E2E_KR.md)
