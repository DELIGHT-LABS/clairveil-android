# Clairveil Android

[한국어](README_KR.md) · [Documentation](docs/README.md)

Add shielded balances, deposits, transfers, batch payments and withdrawals to an Android wallet. The SDK discovers notes and verifies proofs; your app keeps the keys and approves each transaction.

Android API 23+ · Clairveil v0.6.1 (audit Suite 2). **For development and testnet use only.**

Add [JitPack](docs/DISTRIBUTION_AND_R8.md#install-from-jitpack) to your repositories, then add the SDK to your app:

```kotlin
implementation("com.github.DELIGHT-LABS:clairveil-android:0.3.0")
```

Use a remote prover or [generate proofs on the device](docs/V2_PROVER.md). Only on-device proving requires bundling circuit files; include just the circuits your app uses.

[Wallet integration](docs/WALLET_API.md) · [Storage and recovery](docs/WALLET_RECOVERY.md) · [Sample app](app/README.md)
