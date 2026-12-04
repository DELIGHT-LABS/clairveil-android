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

With auto-plan enabled, the demo passes the confirmed helper to `prepareAfterHelper` before preparing the next step. If its effects aren't visible yet, the demo stops the sequence and shows the confirmed helper in History. It does not sign again or resume the sequence after a restart.

## Local Maroo EVM

For either Maroo example, set `$MAROO_ANDROID` to the Maroo Android checkout and build the sample with the option below. The standalone sample works with Cosmos and the published SDK never includes this adapter.

Use a Maroo v0.11.1 local node and a v0.6.1 prover with the **same development setup**. Forward the device ports and generate a profile:

```sh
./gradlew :app:installDebug \
  -PclairveilSampleMarooAdapterDir="$MAROO_ANDROID/core/privacy/src/main/java/io/delightlabs/core/privacy/evm"
adb reverse tcp:1317 tcp:1317
adb reverse tcp:8545 tcp:8545
adb reverse tcp:28080 tcp:28080
node tools/maroo-wallet-profile.cjs "$LOCAL_CHAIN_DIR"
```

Import `.clairveil-private/maroo-wallet-profile.json` in **Setup**. This file contains local signing keys. In **Wallet**, check that the chain is `maroo-1` and both services are ready; deposit with Alice, send to Bob, then refresh Bob's notes. `included_unverified` means inclusion was seen but the expected privacy event was not verified.

## Maroo testnet

With the sample adapter installed as above, in **Setup** use **Simulate new deposit from profile** to prepare a fresh proof and check it against the testnet with `eth_call`. Nothing is signed or broadcast. Use your own disposable, funded sender address, the operator's manifest and four matching verification keys, and a trusted prover:

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1
```

Import `.clairveil-private/maroo-simulation.json`. Add an optional `prover_token` only to that private file, never to source or app assets. Use HTTPS for remote proving; HTTP is allowed only on loopback. Never share either generated profile. By default profiles live in the ignored directory; explicit output may also go under `clairveil/build/` or to a private location outside the checkout.
