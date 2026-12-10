#!/usr/bin/env bash
set -euo pipefail
umask 077

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
state="${CLAIRVEIL_E2E_DIR:-$root/clairveil/build/e2e-v061}"
reference="$state/reference"
artifacts="${CLAIRVEIL_E2E_ARTIFACTS:-$root/clairveil/build/real-proof-artifacts-v061}"
rpc_port="${CLAIRVEIL_E2E_RPC_PORT:-28657}"
rest_port="${CLAIRVEIL_E2E_REST_PORT:-29317}"
prover_port="${CLAIRVEIL_E2E_PROVER_PORT:-28080}"
grpc_port="${CLAIRVEIL_E2E_GRPC_PORT:-29090}"
p2p_port="${CLAIRVEIL_E2E_P2P_PORT:-28656}"
proving_mode="${CLAIRVEIL_E2E_PROVING:-http}"
[[ "$proving_mode" == http || "$proving_mode" == native ]] || { echo "Expected http or native proving." >&2; exit 1; }
node="$state/bin/clairveild"
node_dir="$state/node"
[[ "$state" == /* && "$artifacts" == /* ]] || { echo "E2E directories must be absolute paths." >&2; exit 1; }

stop_service() {
    local name="$1" pid command
    [[ -f "$state/$name.pid" ]] || return 0
    pid="$(< "$state/$name.pid")"
    [[ "$pid" =~ ^[1-9][0-9]*$ ]] || { echo "Invalid service PID file." >&2; return 1; }
    command="$(ps -p "$pid" -o command= 2>/dev/null || true)"
    if [[ "$command" == "$state/bin/"* ]]; then
        kill "$pid"
        for _ in {1..60}; do
            kill -0 "$pid" 2>/dev/null || break
            sleep 1
        done
    elif [[ -n "$command" ]]; then
        echo "Refusing to stop unrelated PID $pid" >&2
        return 1
    fi
    rm -f "$state/$name.pid"
}

case "${1:-up}" in
    stop)
        stop_service prover
        stop_service node
        exit 0
        ;;
    test)
        export CLAIRVEIL_COSMOS_E2E_DIR="$state"
        cd "$root"
        exec ./gradlew :clairveil:testDebugUnitTest -PclairveilLiveE2e \
            --tests 'io.clairveil.e2e.*Test'
        ;;
    serve)
        export CLAIRVEIL_E2E_FOREGROUND=1
        ;;
    up) ;;
    *) echo "Usage: bash tools/cosmos-v2-e2e.sh {up|serve|test|stop}" >&2; exit 1 ;;
esac

node "$root/tools/private-output.cjs" "$state" "$artifacts"
ports=("$rpc_port" "$rest_port" "$grpc_port" "$p2p_port")
if [[ "$proving_mode" == http ]]; then ports+=("$prover_port"); fi
for port in "${ports[@]}"; do
    if lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
        echo "Port $port is occupied; set CLAIRVEIL_E2E_*_PORT to unused ports." >&2
        exit 1
    fi
done

mkdir -p "$state/bin"
chmod 700 "$state"
expected_commit=fad307abddd0daa1c880f2e423668f5c58a0e578
if [[ ! -d "$reference" ]]; then
    upstream="${CLAIRVEIL_UPSTREAM:-$root/../clairveil}"
    [[ "$(git -C "$upstream" rev-parse 'v0.6.1^{commit}')" == "$expected_commit" ]]
    mkdir -p "$reference"
    git -C "$upstream" archive v0.6.1 | tar -x -C "$reference"
    git -C "$upstream" rev-parse 'v0.6.1^{commit}' >"$reference/.source-commit"
fi
[[ "$(< "$reference/.source-commit")" == "$expected_commit" ]]
cp "$root/tools/cosmos-v2-e2e/main.go" "$reference/cmd/android-cosmos-e2e.go"
(
    cd "$reference"
    go build -o "$node" ./cmd/clairveild
    if [[ "$proving_mode" == http ]]; then go build -o "$state/bin/clairveil-proverd" ./cmd/clairveil-proverd; fi
    if [[ ! -f "$state/wallets.json" ]]; then
        if [[ ! -d "$artifacts" ]]; then
            go build -o "$state/bin/clairveil-setup" ./cmd/clairveil-setup
            GOMAXPROCS=4 GOMEMLIMIT=4GiB "$state/bin/clairveil-setup" --out "$artifacts" --development >"$state/setup.log" 2>&1
        fi
        go run ./cmd/android-cosmos-e2e.go "$state" "$artifacts" \
            "$root/clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json"
    fi
)

chain="$(jq -r .chain_id "$state/audit-config.json")"
if [[ ! -f "$node_dir/config/genesis.json" ]]; then
    "$node" init android-v2-e2e --home "$node_dir" --chain-id "$chain" \
        --audit-config "$state/audit-config.json" >"$state/init.log" 2>&1
    "$node" keys add validator --home "$node_dir" --keyring-backend test --output json \
        >"$state/validator.json" 2>"$state/key-init.log"
    validator="$(jq -r .address "$state/validator.json")"
    "$node" add-genesis-account "$validator" 100000000000000uclair --home "$node_dir" >/dev/null
    for role in alice bob relayer; do
        address="$(jq -r --arg role "$role" '.[$role].address' "$state/wallets.json")"
        "$node" add-genesis-account "$address" 1000000000000uclair --home "$node_dir" >/dev/null
    done
    "$node" gentx validator 1000000000uclair --home "$node_dir" --chain-id "$chain" \
        --keyring-backend test >"$state/gentx.log" 2>&1
    "$node" collect-gentxs --home "$node_dir" >"$state/collect.log" 2>&1
    jq '.consensus.params.block.max_gas = "1000000000"' "$node_dir/config/genesis.json" >"$state/genesis.tmp"
    mv "$state/genesis.tmp" "$node_dir/config/genesis.json"
fi

if [[ "$proving_mode" == native ]]; then
    [[ "${CLAIRVEIL_E2E_MANIFEST_SHA256:-}" =~ ^[a-f0-9]{64}$ ]] || { echo "Set CLAIRVEIL_E2E_MANIFEST_SHA256 to the trusted test artifact set hash." >&2; exit 1; }
fi
jq -n --arg rest "http://127.0.0.1:$rest_port" --arg rpc "http://127.0.0.1:$rpc_port" \
    --arg prover "http://127.0.0.1:$prover_port" --arg artifacts "$artifacts" \
    --arg mode "$proving_mode" --arg pin "${CLAIRVEIL_E2E_MANIFEST_SHA256:-}" \
    '{rest: $rest, rpc: $rpc, artifacts: $artifacts} + (if $mode == "http" then {prover: $prover} else {manifest_sha256: $pin} end)' >"$state/endpoints.json"

cleanup() {
    local status="$?"
    trap - EXIT
    if [[ "$status" != 0 || "${CLAIRVEIL_E2E_FOREGROUND:-0}" == 1 ]]; then
        stop_service prover || true
        stop_service node || true
    fi
    exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

nohup "$node" start --home "$node_dir" --audit-config "$state/audit-config.json" \
    --audit-artifacts "$artifacts" --rpc.laddr "tcp://127.0.0.1:$rpc_port" \
    --p2p.laddr "tcp://127.0.0.1:$p2p_port" --p2p.pex=false --api.enable \
    --api.address "tcp://127.0.0.1:$rest_port" --grpc.address "127.0.0.1:$grpc_port" \
    --grpc-web.enable=false --minimum-gas-prices 0.0001uclair --log_no_color \
    >"$state/node.log" 2>&1 </dev/null &
echo "$!" >"$state/node.pid"
if [[ "$proving_mode" == http ]]; then
    CLAIRVEIL_PRIVACY_ZK_ARTIFACT_DIR="$artifacts" nohup "$state/bin/clairveil-proverd" \
        -listen "127.0.0.1:$prover_port" -write-timeout 0s \
        >"$state/prover.log" 2>&1 </dev/null &
    echo "$!" >"$state/prover.pid"
fi

prover_ready() { [[ "$proving_mode" == native ]] || curl -fsS --connect-timeout 2 --max-time 5 "http://127.0.0.1:$prover_port/readyz" >/dev/null 2>&1; }
services_alive() { kill -0 "$(< "$state/node.pid")" 2>/dev/null && { [[ "$proving_mode" == native ]] || kill -0 "$(< "$state/prover.pid")" 2>/dev/null; }; }

for _ in {1..120}; do
    if curl -fsS --connect-timeout 2 --max-time 5 "http://127.0.0.1:$rest_port/clairveil/privacy/v2/audit/configuration" >/dev/null 2>&1 && \
        prover_ready; then
        echo "Local Cosmos V2 node ready ($proving_mode proving). State: $state"
        if [[ "${CLAIRVEIL_E2E_FOREGROUND:-0}" == 1 ]]; then
            while services_alive; do sleep 1; done
            exit 0
        fi
        exit 0
    fi
    if ! services_alive; then
        echo "Service exited. Inspect $state/node.log and $state/prover.log" >&2
        exit 1
    fi
    sleep 1
done
echo "Readiness timed out. Inspect $state/node.log and $state/prover.log" >&2
exit 1
