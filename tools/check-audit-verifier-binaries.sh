#!/usr/bin/env bash
set -euo pipefail
directory="${1:?Missing generated JNI library directory}"
: "${ANDROID_NDK_HOME:?Binary verification requires ANDROID_NDK_HOME}"
case "$(uname -s)" in
  Darwin) host=darwin-x86_64 ;;
  Linux) host=linux-x86_64 ;;
  *) exit 1 ;;
esac
llvm="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
  library="$directory/$abi/libclairveil_audit_verifier.so"
  [[ -s "$library" ]]
  headers="$("$llvm/llvm-readelf" -lW "$library")"
  [[ "$headers" == *LOAD* ]]
  while read -r offset virtual align; do
    if (( align < 16384 || align % 16384 != 0 || offset % 16384 != virtual % 16384 )); then
      printf 'Invalid 16 KB LOAD alignment: %s\n' "$abi" >&2
      exit 1
    fi
  done < <(printf '%s\n' "$headers" | awk '$1 == "LOAD" {print $2, $3, $NF}')
  symbols="$("$llvm/llvm-nm" --dynamic --defined-only "$library" | awk '{print $NF}')"
  for method in NativeAuditVerifier_verifyNative NativeAuditProver_supportedKindsNative \
      NativeAuditProver_provePinnedNative NativeAuditProver_warmUpPinnedNative NativeAuditProver_clearCacheNative NativeAuditProver_lastTimingsNative; do
    symbol="Java_io_clairveil_prover_v2_gnark_$method"
    if [[ $'\n'"$symbols"$'\n' != *$'\n'"$symbol"$'\n'* ]]; then
      printf 'Missing JNI export %s: %s\n' "$symbol" "$abi" >&2
      exit 1
    fi
  done
  printf 'Verified prover/verifier JNI exports and 16 KB ELF segments: %s\n' "$abi"
done
