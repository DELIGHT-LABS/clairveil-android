#!/usr/bin/env bash
# Start Maroo v0.11.1 and the matching Clairveil prover on the development Mac.
set -euo pipefail
umask 077

root="$(cd "$(dirname "$0")/.." && pwd)"
lab="$root/build/maroo-local-v0111"
src="$lab/maroo"
commit=3d9c5b9bda77507692ae620597e5f14443f25b57
node_home="$lab/node"
export CLAIRVEIL_PRIVACY_ZK_ARTIFACT_DIR="$lab/artifacts"
export CLAIRVEIL_PRIVACY_ZK_RUNTIME_ENVIRONMENT=development
export CLAIRVEIL_PRIVACY_ZK_PREFLIGHT_MODE=strict
export GOTOOLCHAIN=go1.26.10+auto GOWORK=off
unset TEST_SOLIDITY MAROO_PRIVACY_GENESIS

mkdir -p "$lab/bin"
shlock -f "$lab/launcher.pid" -p "$$" || { echo "Maroo launcher already active: $lab" >&2; exit 1; }
node_pid=
prover_pid=
staging=
cleanup() {
    for pid in "$node_pid" "$prover_pid"; do
        if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    done
    if [[ -n "$staging" ]]; then rm -rf -- "$staging"; fi
    rm -f "$lab/launcher.pid"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [[ ! -d "$src" ]]; then
    staging="$(mktemp -d "$lab/source.XXXXXX")"
    checkout="${MAROO_SOURCE_DIR:-$root/../maroo}"
    if ! git -C "$checkout" cat-file -e "$commit^{commit}" 2>/dev/null; then
        if [[ -n "${MAROO_SOURCE_DIR:-}" ]]; then
            echo "MAROO_SOURCE_DIR must contain Maroo v0.11.1 ($commit): $checkout" >&2
            exit 1
        fi
        echo "Fetching Maroo v0.11.1 for the local chain"
        checkout="$staging/checkout"
        git clone --depth 1 --branch v0.11.1 https://github.com/DELIGHT-LABS/maroo.git "$checkout"
    fi
    mkdir "$staging/source"
    git -C "$checkout" archive "$commit" | tar -x -C "$staging/source"
    mv "$staging/source" "$src"
    rm -rf -- "$staging"
    staging=
fi
cd "$src"
export PATH="$lab/bin:$PATH"
if [[ ! -x "$lab/bin/marood" ]]; then
    echo "Building marood v0.11.1"
    make -o go.sum build VERSION=v0.11.1 COMMIT="$commit" BUILDDIR="$lab/bin"
fi
if [[ ! -x "$lab/bin/clairveil-proverd" || ! -x "$lab/bin/clairveil-setup" ]]; then
    echo "Building Clairveil v0.6.1 from the module pinned by Maroo"
    go mod download github.com/DELIGHT-LABS/clairveil@v0.6.1
    clairveil="$(go list -m -f '{{.Dir}}' github.com/DELIGHT-LABS/clairveil)"
    (cd "$clairveil" && go build -mod=readonly -o "$lab/bin/" ./cmd/clairveil-setup ./cmd/clairveil-proverd)
fi

if [[ ! -f "$lab/artifacts/privacy_zk_manifest.json" ]]; then
    if [[ -e "$node_home" || -e "$lab/artifacts" ]]; then
        echo "Existing chain or artifact directory has no matching manifest: $lab" >&2
        exit 1
    fi
    echo "Generating development circuits and keys for this local chain"
    staging="$(mktemp -d "$lab/setup.XXXXXX")"
    clairveil-setup --development --out "$staging/artifacts"
    test -s "$staging/artifacts/privacy_zk_manifest.json"
    mv "$staging/artifacts" "$lab/artifacts"
    rmdir "$staging"
    staging=
fi

for port in 26656 26657 1317 9090 8545 8546 28080; do
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        echo "Port $port is already in use" >&2
        exit 1
    fi
done
if [[ ! -d "$node_home" ]]; then
    # Run the release's genesis setup in a new temporary node home. Publish it
    # only after gentx and validate-genesis succeed, so a retry can start cleanly.
    staging="$(mktemp -d "$lab/genesis.XXXXXX")"
    export MAROO_INIT_HOME="$staging/node"
    sed -e 's|^CHAINDIR=.*$|CHAINDIR="${MAROO_INIT_HOME:?}"|' \
        -e '/^# Start the node\./,$d' local_node.sh > local_init_isolated.sh
    echo "Initializing maroo-1. Log: $lab/init.log"
    bash local_init_isolated.sh -y --no-install >"$lab/init.log" 2>&1
    mv "$MAROO_INIT_HOME" "$node_home"
    rmdir "$staging"
    staging=
fi
clairveil-proverd -listen 127.0.0.1:28080 -write-timeout 0s >"$lab/prover.log" 2>&1 &
prover_pid=$!
marood start --home "$node_home" --pruning nothing --minimum-gas-prices 8000000000000aokrw \
    --evm.min-tip=0 --json-rpc.api eth,txpool,personal,net,debug,web3 \
    --p2p.laddr tcp://127.0.0.1:26656 --rpc.laddr tcp://127.0.0.1:26657 \
    --grpc.address 127.0.0.1:9090 \
    --json-rpc.address 127.0.0.1:8545 --json-rpc.ws-address 127.0.0.1:8546 >"$lab/node.log" 2>&1 &
node_pid=$!
echo "Starting Maroo and Clairveil. Logs: $lab/node.log and $lab/prover.log"
while kill -0 "$node_pid" 2>/dev/null && kill -0 "$prover_pid" 2>/dev/null; do
    if bash "$root/tools/maroo-local-ready.sh" "$node_home/config/genesis.json" 2>/dev/null; then
        echo "READY  maroo-1  EVM 815 http://127.0.0.1:8545  REST http://127.0.0.1:1317  prover http://127.0.0.1:28080"
        while kill -0 "$node_pid" 2>/dev/null && kill -0 "$prover_pid" 2>/dev/null; do sleep 2; done
        break
    fi
    sleep 2
done
for service in node prover; do
    if [[ "$service" == node ]]; then pid="$node_pid"; else pid="$prover_pid"; fi
    if ! kill -0 "$pid" 2>/dev/null; then
        echo "The $service exited. Log: $lab/$service.log" >&2
        awk '/^(Error:|panic:|fatal error:|unknown flag:)/ {print; exit}' "$lab/$service.log" >&2
    fi
done
exit 1
