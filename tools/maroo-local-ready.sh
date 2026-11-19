#!/usr/bin/env bash
# Probe the same local chain identity and service endpoints used by the sample wallet.
set -euo pipefail
genesis="${1:?Expected local genesis.json path}"
nonce="$(jq -er '.app_state.privacy.network_nonce32 | strings | select(length == 44)' "$genesis")"
initial="$(jq -er '.app_state.privacy.initial_height | tonumber' "$genesis")"
get=(curl -fsS --max-time 2)
"${get[@]}" http://127.0.0.1:26657/status |
    jq -e '.result.node_info.network == "maroo-1" and (.result.sync_info.latest_block_height | tonumber) > 0' >/dev/null
"${get[@]}" -H 'Content-Type: application/json' -d '{"jsonrpc":"2.0","id":1,"method":"eth_chainId","params":[]}' http://127.0.0.1:8545 |
    jq -e '.result == "0x32f"' >/dev/null
"${get[@]}" http://127.0.0.1:1317/clairveil/privacy/v2/audit/configuration |
    jq -e --arg nonce "$nonce" --argjson initial "$initial" '
        .network_nonce == $nonce and (.initial_height | tonumber) == $initial and
        (.state_height | tonumber) >= $initial and (.circuit_identity | strings | length) > 0' >/dev/null
"${get[@]}" http://127.0.0.1:28080/readyz |
    jq -e '.version == "v1" and .service == "clairveil-proverd" and .status == "ready" and
        (.routes | arrays | index("/v2/prover/audit-field")) != null' >/dev/null
