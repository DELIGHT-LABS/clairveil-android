# Clairveil SDK sample

This unpublished app is a wallet integration example for the reference Cosmos V2 localnet. The SDK prepares one
verified transaction at a time; the app owns approval, the development signers, encrypted storage and submission records.
Do not import a real wallet or use these keys, artifacts or the in-process relayer in production.

## Run on a physical device

Start the [local node and trusted Prover](../docs/COSMOS_V2_LOCAL_E2E.md). In a second terminal, connect one
USB device, enable USB debugging and accept its authorization prompt. With several devices, set `ANDROID_SERIAL`.

```sh
# Optional read-only validation of the actual profile, signers, network pins and Prover; no device required.
bash tools/sample-app-local.sh check
bash tools/sample-app-local.sh install
# Optional: broadcasts transactions with disposable funds on the local chain.
bash tools/sample-app-local.sh test
```

The script installs the debug APK without clearing application data, forwards the two local ports with
`adb reverse`, and provisions a private development profile. Never share the generated profile: it contains
local signing keys. The app moves it into its Android Keystore-encrypted vault after a successful import.
Ordinary Gradle builds neither provision a device nor broadcast any transactions.

| Screen | What to check |
| --- | --- |
| Wallet | Compare the ordinary bank balance with `refreshBalance`, the module reserve and the scan cursor. An unfinished scan or unknown spent evidence is shown separately from a real zero. Refresh resumes the checkpoint. |
| Send | Deposit, transfer, batch, withdraw or use a distinct local relayer for the final withdrawal. |
| Notes | Inspect recovered notes, spent evidence and reservations. A genesis rescan keeps the submission journal and reservations. |
| History | Copy a transaction hash; verify a public, recipient-encrypted or self-view disclosure. |
| Setup | Inspect trust pins and configure the REST and trusted Prover origins. A different Prover does not inherit the previous bearer token. |

With **Auto-plan off** one action runs. With it on, the app can prepare the next step after confirmation
and rescan. **Auto-sign off** requires approval for each step; with it on the upfront approval covers the
specified request only, with one expiry and a 32-transaction ceiling. Zero-note/merge/split helpers always
use the user signer; only the final relayed withdrawal uses the relayer. An uncertain broadcast is reconciled
by hash and scan, never by automatically signing again.

The device test drives the app's wallet flows and tests encrypted SQLite/Keystore storage. It is distinct from the
[host-side real-chain E2E](../docs/COSMOS_V2_LOCAL_E2E.md). The example stores encrypted partitions of up to 16 MiB;
large production wallets should use indexed storage implementing the SDK's atomic contracts.


## Transfer and scan notes on local Maroo

Run `bash tools/maroo-local.sh` on the Mac. On first launch it looks for the pinned v0.11.1 commit in `../maroo` and downloads the release from the official repository if that commit is unavailable. To use another local checkout, run `MAROO_SOURCE_DIR=/path/to/maroo bash tools/maroo-local.sh`. Later launches reuse the prepared source in the build directory.

`READY` requires a positive block height on `maroo-1`, EVM chain ID 815, a privacy REST network nonce and initial height matching the local genesis, and a ready prover advertising the audit-field route. Connect an Android device with USB debugging enabled, then use a second terminal.

```sh
bash tools/maroo-wallet-device.sh <device-serial>
```

The script installs the debug app, forwards the three local service ports and provisions the genesis-matched verification keys and funded development accounts through app-private storage. Open Wallet and check for `maroo-1`, `Node: connected` and `Prover: ready`.

1. Select Alice. In **Send → Deposit → Base units**, enter `10` and approve. Open **Notes** and look for a `10 aokrw` note marked `VERIFIED_UNSPENT`.
2. Select **Send → Transfer → Base units**, enter `3` and use **Fill development address** for Bob. Leave Auto-plan enabled and approve each step. With a single input note, the SDK can first prepare a zero-amount helper note.
3. Switch to Bob in **Wallet**. Use **Refresh & scan** and open **Notes** to see the `3 aokrw` output. Alice spends her original input and receives change. **History** shows the EVM hash and block height of each confirmed step.

Append `--test-transfer` to the device command to run this scenario automatically. Each run deposits 10 local aokrw for Alice and transfers 3 to Bob. The test checks both balance changes and matches Bob’s newly verified unspent note to the confirmed transaction height.

In **History**, `confirmed` means the receipt and the expected privacy event match. `included_unverified` means the chain included the transaction but the wallet could not verify the expected event. Older transactions can acquire this status when their owner refreshes. A reverted transaction appears as `failed_on_chain`. The wallet releases submitted inputs for a direct transaction once their signed transaction hash matches and all inputs are verified unspent at or after the revert block.

## Maroo testnet

**Setup → Replay confirmed 50 tOKRW deposit** repeats the public deposit at block 22,691,116, immediately before its inclusion, with a sender-aware `eth_call`. It works without a wallet profile.

**Setup → Simulate new deposit from profile** creates a disposable note, proves it with the selected prover, verifies the proof on-device and simulates the deposit at the latest state. Both actions are unsigned. The sample adapter implements the four direct V2 calls in [IPrivacy 0.1.0](https://app.unpkg.com/@maroo-chain/contracts@0.1.0/files/dist/abi/precompiles/privacy/IPrivacy.js).

Place the operator's `privacy_zk_manifest.json` and four matching VK files in one directory. The following command prepares the import file. Supply the sender's public EVM address and a base-unit amount within its testnet balance. Add the optional `prover_token` field to the profile if required by the selected operator.

```sh
node tools/maroo-simulation-profile.cjs "$ARTIFACT_DIR" "$PROVER_ORIGIN" "$SENDER" 1 maroo-simulation.json
```

Use HTTPS for a remote prover or an HTTP loopback origin for a local test prover. The app checks the operator files against the recorded network and circuit pins. The prover must hold the matching proving keys and receive the disposable note witness. On 2026-11-18 the [testnet circuit configuration](https://api-testnet.maroo.io/clairveil/privacy/v1/circuit_config) reported `manifest_available: false`.
