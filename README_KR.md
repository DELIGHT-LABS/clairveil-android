# Clairveil Android

[English](README.md) · [전체 문서](docs/README_KR.md)

안드로이드 지갑에서 보호 잔액을 조회하고 입금·송금·일괄 송금·출금할 수 있습니다. SDK는 노트 조회와 증명 검증을 맡고, 키 보관과 거래 승인은 앱에서 처리합니다.

Android API 23 이상 · Clairveil v0.6.1(감사 규격 Suite 2). **개발·테스트넷 전용입니다.**

[JitPack 저장소를 설정](docs/DISTRIBUTION_AND_R8_KR.md#jitpack으로-설치하기)한 뒤 앱 모듈에 SDK를 추가하세요.

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:0.3.0")
```

원격 prover와 [기기 내 증명](docs/V2_PROVER_KR.md) 중 선택할 수 있습니다. 기기에서 증명을 생성할 때만 앱에 필요한 회로 파일을 추가하세요.

[지갑 연동](docs/WALLET_API_KR.md) · [저장과 복구](docs/WALLET_RECOVERY_KR.md) · [샘플 앱](app/README_KR.md)
