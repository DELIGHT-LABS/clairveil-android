#!/usr/bin/env bash
set -euo pipefail
tools="$(cd "$(dirname "$0")/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
export PATH="$tmp:$PATH" FIXTURES="$tmp"
cat > "$tmp/curl" <<'CURL'
#!/usr/bin/env bash
case "${!#}" in
    http://127.0.0.1:26657/status) file=comet ;;
    http://127.0.0.1:8545) file=evm ;;
    http://127.0.0.1:1317/clairveil/privacy/v2/audit/configuration) file=rest ;;
    http://127.0.0.1:28080/readyz) file=prover ;;
    *) exit 2 ;;
esac
cat "$FIXTURES/$file"
CURL
chmod +x "$tmp/curl"
nonce=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
echo '{"result":{"node_info":{"network":"maroo-1"},"sync_info":{"latest_block_height":"4"}}}' > "$tmp/comet"
echo '{"result":"0x32f"}' > "$tmp/evm"
echo '{"version":"v1","service":"clairveil-proverd","status":"ready","routes":["/v2/prover/audit-field"]}' > "$tmp/prover"
jq -n --arg n "$nonce" '{app_state:{privacy:{network_nonce32:$n,initial_height:1}}}' > "$tmp/genesis"
jq -n --arg n "$nonce" '{network_nonce:$n,initial_height:"1",state_height:"4",circuit_identity:"AQ=="}' > "$tmp/rest"
check=(bash "$tools/maroo-local-ready.sh" "$tmp/genesis")
"${check[@]}"
reject() {
    local service="$1" filter="$2"
    mv "$tmp/$service" "$tmp/original"
    jq "$filter" "$tmp/original" > "$tmp/$service"
    if "${check[@]}"; then echo "Unexpected READY with $service: $filter" >&2; exit 1; fi
    mv "$tmp/original" "$tmp/$service"
}
reject comet '.result.node_info.network = "other"'
reject comet '.result.sync_info.latest_block_height = "0"'
reject evm '.result = "0x1"'
reject rest '.network_nonce = "other"'
reject rest '.initial_height = "3"'
reject rest 'del(.circuit_identity)'
reject prover '.status = "unavailable"'
reject prover '.routes = []'
reject prover '.routes = "/v2/prover/audit-field"'
rm "$tmp/rest"
if "${check[@]}" 2>/dev/null; then echo 'Unexpected READY without REST' >&2; exit 1; fi
echo 'Maroo readiness checks passed (1 ready, 10 rejected).'
