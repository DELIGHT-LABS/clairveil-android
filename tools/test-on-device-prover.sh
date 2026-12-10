#!/usr/bin/env bash
# Explicit test inputs only; this script installs the SDK test APK, not a wallet.
set -euo pipefail
if [[ $# -lt 2 || $# -gt 4 ]]; then
  echo 'usage: bash tools/test-on-device-prover.sh ARTIFACT_DIR TRUSTED_MANIFEST_SHA256 [TRANSFER|DEPOSIT,WITHDRAW,...] [RUNS]' >&2
  echo 'Set CLAIRVEIL_PROOF_ABI=armeabi-v7a to select and require a 32-bit ARM process.' >&2
  echo 'Set CLAIRVEIL_PROOF_MODE=prewarm for 64-bit pairs (default: DEPOSIT,WITHDRAW,TRANSFER, one pair per scenario).' >&2
  echo 'CLAIRVEIL_PROOF_WINDOW_MS sets the prewarm comparison window in milliseconds (default: 5000).' >&2
  exit 2
fi
root=$(cd "$(dirname "$0")/.." && pwd)
artifacts=$(cd "$1" && pwd)
pin=$2
mode=${CLAIRVEIL_PROOF_MODE:-legacy}
case "$mode" in
  legacy) circuits=${3:-TRANSFER}; runs=${4:-2};;
  prewarm) circuits=${3:-DEPOSIT,WITHDRAW,TRANSFER}; runs=${4:-1};;
  *) echo 'CLAIRVEIL_PROOF_MODE must be legacy or prewarm' >&2; exit 2;;
esac
[[ $pin =~ ^[0-9a-f]{64}$ && $runs =~ ^[1-8]$ ]]
abi=${CLAIRVEIL_PROOF_ABI:-}
install_args=(-r -t)
instrument_args=(-e class io.clairveil.prover.v2.OnDeviceProverDeviceTest
  -e proofCircuits "$circuits" -e proofManifestSha256 "$pin" -e proofRuns "$runs")
case "$abi" in
  armeabi-v7a|x86) abi_bits=32;;
  arm64-v8a|x86_64) abi_bits=64;;
  '') abi_bits=;;
  *) echo "Unsupported test ABI: $abi" >&2; exit 2;;
esac
if [[ -n $abi ]]; then
  install_args+=(--abi "$abi")
  instrument_args+=(-e proofProcessBits "$abi_bits")
fi
if [[ $mode == prewarm ]]; then
  window_ms=${CLAIRVEIL_PROOF_WINDOW_MS:-5000}
  [[ $abi_bits != 32 ]] || { echo 'Prewarm pairs require a 64-bit process' >&2; exit 2; }
  [[ $window_ms =~ ^[1-9][0-9]{0,4}$ ]] && (( window_ms <= 60000 )) || {
    echo 'CLAIRVEIL_PROOF_WINDOW_MS must be between 1 and 60000' >&2; exit 2;
  }
  [[ ",$circuits," != *,BATCH_TRANSFER,* ]] || { echo 'Use legacy mode to benchmark batch transfer' >&2; exit 2; }
  instrument_args+=(-e proofMode prewarm -e proofWindowMs "$window_ms")
fi
if command -v sha256sum >/dev/null; then hash=(sha256sum); else hash=(shasum -a 256); fi
actual=$("${hash[@]}" "$artifacts/privacy_zk_manifest.json")
[[ ${actual%% *} == "$pin" ]] || { echo 'Unexpected manifest checksum' >&2; exit 1; }
IFS=',' read -r -a kinds <<< "$circuits"
files=(privacy_zk_manifest.json)
for kind in "${kinds[@]}"; do
  case "$kind" in
    DEPOSIT) stem=deposit;; WITHDRAW) stem=spend;; TRANSFER) stem=joinsplit_2x2;; BATCH_TRANSFER) stem=batch_joinsplit_16x32;; *) echo "Unknown circuit: $kind" >&2; exit 2;;
  esac
  for suffix in r1cs pk vk; do files+=("privacy_${stem}_audit_field_u128_v1_${suffix}.bin"); done
done
for name in "${files[@]}"; do [[ -s "$artifacts/$name" ]] || { echo "Missing $name" >&2; exit 1; }; done
cd "$root"
./gradlew :clairveil:assembleDebugAndroidTest
test_user=$(adb shell am get-current-user | tr -d '\r')
[[ $test_user =~ ^[0-9]+$ ]]
adb install "${install_args[@]}" --user "$test_user" clairveil/build/outputs/apk/androidTest/debug/clairveil-debug-androidTest.apk
pkg=io.clairveil.test
out=files/clairveil-prover-fixture
adb shell run-as "$pkg" --user "$test_user" mkdir -p "$out"
for name in "${files[@]}"; do
  adb shell -T run-as "$pkg" --user "$test_user" dd "of=$out/$name" bs=65536 < "$artifacts/$name" >/dev/null
done
report=$(adb shell am instrument --user "$test_user" -w -r "${instrument_args[@]}" "$pkg/androidx.test.runner.AndroidJUnitRunner")
printf '%s\n' "$report"
[[ $report == *'OK (1 test)'* && $report != *'FAILURES!!!'* ]] || exit 1
if [[ $mode == prewarm ]]; then
  check_pair() {
    local scenario=$1 kind=$2 run arm
    for ((run = 1; run <= runs; run++)); do
      for arm in cold prewarm; do
        [[ $report == *"prewarmSample=scenario=$scenario circuit=$kind run=$run arm=$arm processBits=64 verified=true "* ]] || {
          echo "Missing verified $scenario timing for $kind pair $run ($arm)" >&2; exit 1;
        }
      done
    done
  }
  for kind in "${kinds[@]}"; do check_pair entry "$kind"; done
  if [[ ",$circuits," == *,TRANSFER,* && ",$circuits," == *,WITHDRAW,* ]]; then check_pair switch WITHDRAW; fi
else
  for kind in "${kinds[@]}"; do
    for ((run = 1; run <= runs; run++)); do
      [[ $report == *"provingSample=circuit=$kind run=$run "* ]] || { echo "Missing verified timing for $kind run $run" >&2; exit 1; }
    done
  done
fi
