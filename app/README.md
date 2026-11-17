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
large production wallets should use indexed storage implementing the SDK's atomic contracts. No deployed EVM V2
adapter or production relay service is bundled.
