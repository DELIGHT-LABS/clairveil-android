#!/usr/bin/env bash
set -euo pipefail
umask 077
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
state="${CLAIRVEIL_E2E_DIR:-$root/clairveil/build/e2e-v061}"
cd "$root"
mode="${1:-install}"
case "$mode" in
    profile)
        node tools/sample-app-profile.cjs "$state" "$state/sample-profile.json"
        exit 0
        ;;
    check)
        node tools/sample-app-profile.cjs "$state" "$state/sample-profile.json"
        ./gradlew :app:testDebugUnitTest -PclairveilSamplePreflight="$state/sample-profile.json" --tests 'io.clairveil.sample.preflight.*'
        exit 0
        ;;
    install|test) ;;
    *) echo "Usage: bash tools/sample-app-local.sh {profile|check|install|test}" >&2; exit 1 ;;
esac
# Never provision every connected device. Without an explicit serial, select one USB device only.
serial="${ANDROID_SERIAL:-$(adb -d get-serialno)}"
[[ -n "$serial" && "$serial" != unknown ]] || { echo "Connect and authorize a device or set ANDROID_SERIAL." >&2; exit 1; }
device=(adb -s "$serial")
[[ "$("${device[@]}" get-state)" == device ]]
node tools/sample-app-profile.cjs "$state" "$state/sample-profile.json"
./gradlew :app:assembleDebug
"${device[@]}" install -r app/build/outputs/apk/debug/app-debug.apk
"${device[@]}" shell am force-stop io.clairveil.sample
"${device[@]}" shell run-as io.clairveil.sample mkdir -p files
"${device[@]}" shell -T "run-as io.clairveil.sample sh -c 'umask 077; cat > files/local-bootstrap.tmp && mv files/local-bootstrap.tmp files/local-bootstrap.json'" <"$state/sample-profile.json"
rest_port="$(node -e 'console.log(new URL(JSON.parse(require("fs").readFileSync(process.argv[1])).rest).port)' "$state/endpoints.json")"
prover_port="$(node -e 'console.log(new URL(JSON.parse(require("fs").readFileSync(process.argv[1])).prover).port)' "$state/endpoints.json")"
"${device[@]}" reverse "tcp:$rest_port" "tcp:$rest_port"
"${device[@]}" reverse "tcp:$prover_port" "tcp:$prover_port"
if [[ "$mode" == test ]]; then
    ./gradlew :app:assembleDebugAndroidTest
    "${device[@]}" install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    report="$state/sample-instrumentation.txt"
    "${device[@]}" shell am instrument -w -e live true io.clairveil.sample.test/androidx.test.runner.AndroidJUnitRunner | tee "$report"
    grep -Eq '^OK \([1-9][0-9]* tests?\)' "$report"
fi
"${device[@]}" shell am start -n io.clairveil.sample/.MainActivity
