#!/usr/bin/env bash
set -euo pipefail
mode="${1:?Usage: build-audit-verifier.sh host|android /absolute/output/directory}"
output="${2:?Missing output directory}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root/clairveil/native/auditverifier"
export CGO_ENABLED=1
export GOMAXPROCS="${GOMAXPROCS:-4}"
go="${CLAIRVEIL_GO:-go}"

if [[ "$mode" == host ]]; then
  : "${JAVA_HOME:?Host JNI compilation requires JAVA_HOME with JNI headers}"
  case "$(uname -s)" in
    Darwin) platform=darwin; library=libclairveil_audit_verifier.dylib ;;
    Linux) platform=linux; library=libclairveil_audit_verifier.so ;;
    *) printf 'Host JNI tests support macOS and Linux.\n' >&2; exit 1 ;;
  esac
  mkdir -p "$output"
  CGO_CFLAGS="-I$JAVA_HOME/include -I$JAVA_HOME/include/$platform" \
    "$go" build -mod=readonly -trimpath -buildvcs=false -buildmode=c-shared -ldflags '-s -w -buildid=' \
    -o "$output/$library" ./cmd/jni
elif [[ "$mode" == android ]]; then
  : "${ANDROID_NDK_HOME:?Android JNI compilation requires ANDROID_NDK_HOME}"
  case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) printf 'Android native builds support macOS and Linux.\n' >&2; exit 1 ;;
  esac
  toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
  for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    case "$abi" in
      arm64-v8a) arch=arm64; triple=aarch64-linux-android ;;
      armeabi-v7a) arch=arm; triple=armv7a-linux-androideabi ;;
      x86_64) arch=amd64; triple=x86_64-linux-android ;;
      x86) arch=386; triple=i686-linux-android ;;
    esac
    printf 'Building audit verifier: %s (API 23, 16 KB ELF alignment)\n' "$abi"
    mkdir -p "$output/$abi"
    compiler="$toolchain/${triple}23-clang"
    [[ -x "$compiler" ]] || { printf 'Configured NDK compiler is missing: %s\n' "$compiler" >&2; exit 1; }
    GOOS=android GOARCH="$arch" GOARM=7 CC="$compiler" \
      "$go" build -mod=readonly -trimpath -buildvcs=false -buildmode=c-shared \
      -ldflags '-s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384' \
      -o "$output/$abi/libclairveil_audit_verifier.so" ./cmd/jni
  done
else
  printf 'Unknown native build mode.\n' >&2
  exit 1
fi
