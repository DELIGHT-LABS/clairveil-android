# Clairveil Android

[한국어](README_KR.md) · [Wallet guide](docs/WALLET_API.md) · [All guides](docs/README.md)

Add shielded balances, deposits, transfers, batch payments and withdrawals to an Android wallet. Your app keeps its signer, keys and approval UI. The SDK discovers notes, prepares a transaction, verifies its proof and submits it when the app approves.

**Compatibility:** Clairveil **v0.6.1**, audit Suite 2, Android API 23+. The Android package is versioned independently. This is an integration SDK: its bundled proof verifier checks public data, but the supplied secret-handling backend and proof artifacts are for development, not production.

## Start here

1. **Add the library.** Inside this repository, use `implementation(project(":clairveil"))`. For another project, follow [Install from a checkout](docs/DISTRIBUTION_AND_R8.md#install-from-a-checkout). The first remote release is planned for **JitPack** as Android SDK tag `v0.1.0`; it is not published yet.
2. **Show a balance.** Open a `ClairveilWalletReader` for the unlocked account and call `refreshBalance(asset)`. This does not need a chain signer or a prover. An unknown available balance is not zero.
3. **Send a payment.** Connect the wallet's existing [Cosmos](docs/COSMOS_SDK_ADAPTER.md) or [EVM](docs/EVM_PRECOMPILE.md) signer. Get consent before sending private proof inputs to a prover; then review and approve each prepared transaction before submitting it.

The [wallet guide](docs/WALLET_API.md) shows these calls in Kotlin. The [sample app](app/README.md) runs them against a disposable local chain.

## Pick a guide

| I want to… | Read |
| --- | --- |
| Restore notes after restart or handle an uncertain transaction | [Storage and recovery](docs/WALLET_RECOVERY.md) |
| Configure a trusted prover or review what leaves the device | [Proof preparation](docs/V2_PROVER.md) |
| Test with a real node, or check what has actually been verified | [Local Cosmos walkthrough](docs/COSMOS_V2_LOCAL_E2E.md) · [Validation](docs/VALIDATION_SUMMARY.md) |
| Work on the SDK or look up a protocol detail | [Documentation index](docs/README.md) |
