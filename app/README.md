# Run the sample wallet

[한국어](README_KR.md) · [SDK integration](../docs/WALLET_API.md)

Use disposable accounts only. The sample owns the signers, approvals and encrypted storage; it is not a production wallet. An ordinary Gradle build neither signs a transaction nor provisions a device.

## Start on a Cosmos local chain

1. Start the [reference node and prover](../docs/COSMOS_V2_LOCAL_E2E.md).
2. Connect a USB device and authorize debugging. If more than one is connected, set `ANDROID_SERIAL`. From the repository root:

```sh
bash tools/sample-app-local.sh install
```

The script installs the debug app, forwards the local ports and imports a private development profile. It does not clear app data. To check the setup without a device, run `bash tools/sample-app-local.sh check`; to exercise transactions with disposable funds, run `bash tools/sample-app-local.sh test`.

| Screen | Try it |
| --- | --- |
| Wallet / Notes | Refresh after a deposit. The scan finds the new note; a verified zero is different from an incomplete scan. |
| Send | Transfer, batch or withdraw. With auto-sign off, approve each step. Zero-note, merge and split fees belong to the user; only the final withdrawal can be sponsored. |
| History | Copy a hash, inspect a Disclosure, or check a pending receipt. An uncertain result is not a reason to sign again. |
| Setup | Check the network and prover. Changing the prover does not transfer its bearer token. |

## Local Maroo EVM

Use a Maroo v0.11.1 local node and a v0.6.1 prover with the **same development setup**. Forward the device ports and generate a profile:

```sh
./gradlew :app:installDebug
adb reverse tcp:1317 tcp:1317
adb reverse tcp:8545 tcp:8545
adb reverse tcp:28080 tcp:28080
node tools/maroo-wallet-profile.cjs "$LOCAL_CHAIN_DIR"
```

Import `.clairveil-private/maroo-wallet-profile.json` in **Setup**. This file contains local signing keys. In **Wallet**, check that the chain is `maroo-1` and both services are ready; deposit with Alice, send to Bob, then refresh Bob's notes. `included_unverified` means inclusion was seen but the expected privacy event was not verified.

## Maroo testnet

**Replay confirmed deposit** repeats a recorded call; **Simulate new deposit** creates a disposable note and simulates it without broadcasting. Neither proves that this app has submitted a new testnet transaction. For the latter, obtain the operator's manifest and four matching verification keys, a trusted prover origin, and the sender's public EVM address:

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1
```

Import `.clairveil-private/maroo-simulation.json`. Add an optional `prover_token` only to that private file, never to source or app assets. Use HTTPS for remote proving; HTTP is allowed only on loopback. Never share either generated profile. By default profiles live in the ignored directory; explicit output may also go under `clairveil/build/` or to a private location outside the checkout.
