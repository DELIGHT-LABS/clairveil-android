# Cosmos V2 Local E2E

[한국어](COSMOS_V2_LOCAL_E2E_KR.md) · [Sample wallet](../app/README.md)

Run the wallet API on the JVM against a local Cosmos node and prover with real proofs. Use disposable accounts and development artifacts.

## Run

Install the [SDK build tools](DISTRIBUTION_AND_R8.md#install-from-a-checkout), Node.js 18 or newer, `git`, `jq`, `curl` and `lsof`. Put a Clairveil checkout containing `v0.6.1` at `../clairveil`, or set `CLAIRVEIL_UPSTREAM` to its path.

From the SDK checkout, start the node and prover:

```sh
bash tools/cosmos-v2-e2e.sh serve
```

The first run can take several minutes to build the services and generate development artifacts. Keep the same artifacts when reusing a chain. Once the services are ready, run the test in another terminal:

```sh
bash tools/cosmos-v2-e2e.sh test
```

Press Ctrl+C in the first terminal to stop the services. For background use, start with `up` instead of `serve` and stop with `bash tools/cosmos-v2-e2e.sh stop`.

## Configuration

| Variable | Default |
| --- | --- |
| `CLAIRVEIL_E2E_DIR` | `clairveil/build/e2e-v061` |
| `CLAIRVEIL_E2E_ARTIFACTS` | `clairveil/build/real-proof-artifacts-v061` |
| `CLAIRVEIL_E2E_RPC_PORT` | `28657` |
| `CLAIRVEIL_E2E_REST_PORT` | `29317` |
| `CLAIRVEIL_E2E_PROVER_PORT` | `28080` |
| `CLAIRVEIL_E2E_GRPC_PORT` | `29090` |
| `CLAIRVEIL_E2E_P2P_PORT` | `28656` |

Use the same settings for `serve`, `test` and `stop`. Set unused ports if the defaults are occupied. Overrides for the two directories must be absolute paths under `.clairveil-private/`, `clairveil/build/`, or a private location outside the checkout. Keep keys and witnesses out of bug reports.

## Results

- Local service URLs are in `endpoints.json` in the state directory.
- Public transaction hashes, heights and gas are in the state directory's `runs/<id>/transactions.json`.
- Gradle reports: `clairveil/build/reports/tests/cosmosV2LiveE2e/testDebugUnitTest` (HTML) and `clairveil/build/test-results/cosmosV2LiveE2e/testDebugUnitTest` (XML).

The suite covers deposits, transfers, batches, withdrawals and recovery after a lost acknowledgement. It uses in-memory note and reservation stores and a local signer for sponsored withdrawal, not an Android persistence or remote relay test. See [test coverage](VALIDATION_SUMMARY.md).
