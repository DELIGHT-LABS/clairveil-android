# Run the sample wallet

[한국어](README_KR.md) · [SDK integration](../docs/WALLET_API.md)

Use disposable test accounts only.

## Start on a Cosmos local chain

Start the [local node and prover](../docs/COSMOS_V2_LOCAL_E2E.md), connect a USB device and authorize debugging. If more than one device is connected, set `ANDROID_SERIAL`. From the repository root:

```sh
bash tools/sample-app-local.sh install
```

This installs the app, forwards ports and imports the development profile. Use `bash tools/sample-app-local.sh check` to check the setup without a device or `bash tools/sample-app-local.sh test` to run transaction tests with disposable funds.

Deposit and refresh in **Wallet / Notes**. In **Send**, keep **Auto-sign** off to approve each step. Check pending transactions in **History**; do not sign again while the result is unknown. The sample pauses if a helper's effects aren't visible and does not resume the sequence after restart.

## Local Maroo EVM

Use a Maroo v0.11.1 local node and Clairveil v0.6.1 prover with the same development artifacts. Set `MAROO_ANDROID` to the Maroo Android checkout and `LOCAL_CHAIN_DIR` to the local chain directory:

```sh
./gradlew :app:installDebug \
  -PclairveilSampleMarooAdapterDir="$MAROO_ANDROID/core/privacy/src/main/java/io/delightlabs/core/privacy/evm"
adb reverse tcp:1317 tcp:1317
adb reverse tcp:8545 tcp:8545
adb reverse tcp:28080 tcp:28080
node tools/maroo-wallet-profile.cjs "$LOCAL_CHAIN_DIR"
```

Import `.clairveil-private/maroo-wallet-profile.json` in **Setup**. Keep it private; it contains local signing keys. In **Wallet**, check for `maroo-1` and confirm the node and prover are ready. Deposit as Alice, send to Bob, then refresh Bob's notes. `included_unverified` means the transaction was included but its expected privacy event could not be verified.

## Maroo testnet

Build with the same Maroo adapter option. Use a funded disposable EVM address, the operator's manifest and four matching verification keys, and a trusted prover:

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1
```

In **Setup → Simulate new deposit from profile**, select `.clairveil-private/maroo-simulation.json`. It checks a fresh proof via `eth_call` without signing or broadcasting. Use HTTPS for a remote prover. If needed, add `prover_token` only to the private profile; do not commit or share it.
