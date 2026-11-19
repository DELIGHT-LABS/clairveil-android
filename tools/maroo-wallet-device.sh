#!/usr/bin/env bash
# Provision a local Maroo sample wallet over USB. Keep development signers in private storage.
set -euo pipefail
umask 077
mode="${2:-}"
[[ "$#" -le 2 && ( -z "$mode" || "$mode" == "--test-transfer" ) ]] || {
    echo "Usage: bash tools/maroo-wallet-device.sh [serial [--test-transfer]]" >&2; exit 2
}
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
lab="$root/build/maroo-local-v0111"
adb_bin="${ADB:-$(command -v adb || true)}"
adb_bin="${adb_bin:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb}"
serial="${1:-${ANDROID_SERIAL:-$("$adb_bin" -d get-serialno)}}"
device=("$adb_bin" -s "$serial")
[[ -n "$serial" && "$("${device[@]}" get-state)" == device ]]
curl -fsS --max-time 5 http://127.0.0.1:28080/readyz >/dev/null
curl -fsS --max-time 5 -H 'Content-Type: application/json' -d '{"jsonrpc":"2.0","id":1,"method":"eth_chainId","params":[]}' http://127.0.0.1:8545 |
    node -e 'const fs=require("node:fs"); if (JSON.parse(fs.readFileSync(0)).result !== "0x32f") throw Error("Expected local EVM 815")'
temp="$(mktemp -d)"
trap 'rm -rf -- "$temp"' EXIT
node tools/maroo-wallet-profile.cjs "$lab" "$temp/profile.json"
if [[ -z "${CLAIRVEIL_GO:-}" ]]; then
    go_root="$(cd "$lab/maroo" && GOWORK=off GOTOOLCHAIN=go1.26.10+auto go env GOROOT)"
    export CLAIRVEIL_GO="$go_root/bin/go"
fi
./gradlew :app:assembleDebug --console=plain
"${device[@]}" install -r app/build/outputs/apk/debug/app-debug.apk
for port in 1317 8545 28080; do "${device[@]}" reverse "tcp:$port" "tcp:$port"; done
"${device[@]}" shell am force-stop io.clairveil.sample
"${device[@]}" shell run-as io.clairveil.sample mkdir -p files
"${device[@]}" shell -T "run-as io.clairveil.sample sh -c 'umask 077; cat > files/local-bootstrap.tmp && mv files/local-bootstrap.tmp files/local-bootstrap.json'" < "$temp/profile.json"
"${device[@]}" shell am start -W -n io.clairveil.sample/.MainActivity
for ((i=0; i<45; i++)); do
    if "${device[@]}" shell run-as io.clairveil.sample test ! -e files/local-bootstrap.json; then
        echo "Local profile imported on $serial. Open Wallet to select Alice or Bob."
        break
    fi
    sleep 1
done
if [[ "$i" -eq 45 ]]; then
    echo "The app has not consumed the profile. Check the message on the Wallet screen." >&2
    exit 1
fi
if [[ "$mode" == "--test-transfer" ]]; then
    ./gradlew :app:assembleDebugAndroidTest --console=plain
    "${device[@]}" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    "${device[@]}" shell am instrument -w -e marooWallet true \
        -e class 'io.clairveil.sample.SampleLiveFlowTest#marooDepositTransferAndRecipientNote' \
        io.clairveil.sample.test/androidx.test.runner.AndroidJUnitRunner | tee "$temp/device-result.txt"
    grep -Eq '^OK \(1 test\)' "$temp/device-result.txt"
    "${device[@]}" shell am start -W -n io.clairveil.sample/.MainActivity
fi
