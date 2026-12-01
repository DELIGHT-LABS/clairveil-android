# 지갑 마이그레이션

이전 앱 전용 V1 포팅 안내는 현재 SDK 계약이 아닙니다.
[지갑 연동·마이그레이션](WALLET_RECOVERY_KR.md), [Cosmos](COSMOS_SDK_ADAPTER_KR.md),
[EVM](EVM_PRECOMPILE_KR.md)을 참고하세요.

기존 앱 signer, 암호화 DB, 승인 UI와 fee 정책은 앱이 계속 소유합니다.
이 정책들을 SDK로 옮기지 않습니다. 인증된 V2 namespace로 전환하더라도 과거 미해결 journal은 보존합니다.
