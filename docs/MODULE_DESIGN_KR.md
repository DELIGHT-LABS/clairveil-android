# 모듈 경계

배포는 Gradle library 모듈 `:clairveil`과 `io.clairveil:clairveil-android` 단일 AAR입니다.
별도 모듈 배포를 지금 추가하거나 앱에 특정 DB·DI framework를 강제하지 않습니다.

## 의존성 방향

```text
core
  <- query / storage / prover
  <- reservation (storage + core)
  <- operation (reservation + storage + prover + core)
  <- wallet (query + operation + 공통 계약)
  <- cosmos 또는 evm
```

두 체인 client는 같은 `ClairveilWallet`을 반환합니다.
선택·scan·예약·proving·검증을 공통 계층에서 한 번만 구현합니다.
체인 어댑터는 검증 완료 공개 effect와 해당 체인의 서명·방송만 연결합니다.

`verifySdkBoundaries`는 체인 소스를 제외한 공통 계층을 컴파일한 뒤 Cosmos/EVM을 각각 독립 컴파일합니다.
Architecture 테스트는 의존성 방향과 legacy privacy runtime 부재도 검사합니다.
추후 core/Cosmos 또는 core/EVM 배포 시 공통 SDK 경계를 독립 추출할 수 있으며, 실제 publication 분리는
아직 도입하지 않습니다. Native proof 엔진은 `clairveil/native/auditverifier`에 격리되어 있고
고정된 gnark에만 의존하며 체인이나 Android wallet에 의존하지 않습니다.

[아키텍처](ARCHITECTURE_KR.md), [패키지](PACKAGE_LAYOUT_KR.md), [지갑 API](WALLET_API_KR.md)를 참고하세요.
