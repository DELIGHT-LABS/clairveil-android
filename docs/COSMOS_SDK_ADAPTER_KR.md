# Cosmos 어댑터

쓰기 대상은 `/clairveil.privacy.v2.MsgDeposit`, `MsgWithdraw`, `MsgTransfer`, `MsgBatchTransfer`뿐입니다.
V1 writer와 deposit proof를 생략하는 설정을 제거했습니다.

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

공통 [지갑 API](WALLET_API_KR.md)를 사용하며 앱에 별도 Cosmos planner/prover 흐름을 만들지 않습니다.
Signer는 주소·compressed secp256k1 공개 키·SIGN_MODE_DIRECT 서명을 제공합니다.
SDK는 proof에 고정된 공개 effect를 정확한 TxBody/AuthInfo/SignDoc/TxRaw로 인코딩합니다.
Fee/gas는 앱 정책이며 회로별 SDK 상수가 아닙니다.

Creator는 실제 체인 signer입니다. Deposit principal은 그 signer와 같아야 하며 relayer로 덮어쓰지 않습니다.
Withdraw 수신자·금액·자산은 검증된 effect에서 가져오고, 최종 출금은 relayer가 서명·수수료 부담을 할 수 있습니다.
인코딩 중 transfer/batch effect를 별도 값으로 바꾸지 않습니다.

서명 전후 runtime·만료·감사 namespace·명시적 미사용 증거를 검사합니다.
접수 hash는 서명한 TxRaw의 SHA-256과 같아야 하며 영수증 조회 전 영속 기록합니다.
일치하는 확정 높이와 code=0이 필요하며 쓰기 retry나 V1 fallback은 없습니다.

`ClairveilCosmosApi`는 공통 V2 조회 API를 확장하고 접수 callback이 있는 방송 구현을 요구합니다.
일부 조회 URL의 `/clairveil/privacy/v1`은 현재 query 계약이지 V1 거래를 제출해도 된다는 뜻이 아닙니다.
커스텀 transport는 snapshot-height 조회를 구현해야 합니다.
[거래](V2_TRANSACTIONS_KR.md)·[검증](VALIDATION_SUMMARY_KR.md)에서 바이트 fixture,
실제 proof 검증과 실제 체인 E2E를 구분합니다.
[로컬 E2E](COSMOS_V2_LOCAL_E2E_KR.md)는 실제 노드·Prover에 이 adapter를 연결하고,
유저 부담 helper와 별도 signer의 최종 relay 출금을 포함합니다.
