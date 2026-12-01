# Wallet Migration

Earlier application-specific V1 porting instructions no longer describe the SDK.
Use [wallet integration and migration](WALLET_RECOVERY.md), [Cosmos](COSMOS_SDK_ADAPTER.md) or [EVM](EVM_PRECOMPILE.md).

Existing host signers, encrypted DBs, approval UI and fee policy remain application-owned.
Do not move those policies into the SDK. Preserve unresolved old journals while moving to an authenticated V2 namespace.
