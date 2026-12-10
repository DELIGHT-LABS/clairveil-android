#!/usr/bin/env bash
set -euo pipefail
mode="${1:?Usage: build-audit-verifier.sh host|android|android-test|linux-arm-test /absolute/output/directory}"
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
elif [[ "$mode" == android || "$mode" == android-test || "$mode" == linux-arm-test ]]; then
  if [[ "$mode" == linux-arm-test ]]; then
    # Static Linux test binaries let QEMU run the patched arithmetic without an Android sysroot.
    target=linux
    cgo=0
  else
    target=android
    cgo=1
    : "${ANDROID_NDK_HOME:?Android JNI compilation requires ANDROID_NDK_HOME}"
    case "$(uname -s)" in
      Darwin) host=darwin-x86_64 ;;
      Linux) host=linux-x86_64 ;;
      *) printf 'Android native builds support macOS and Linux.\n' >&2; exit 1 ;;
    esac
    toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$host/bin"
  fi
  native_source=$PWD
  scratch=$(mktemp -d "${TMPDIR:-/tmp}/clairveil-native.XXXXXXXX")
  trap '[[ -d "$scratch" && ${scratch##*/} == clairveil-native.* ]] && rm -rf -- "$scratch"' EXIT
  abis=(arm64-v8a armeabi-v7a)
  if [[ "$mode" == android ]]; then abis+=(x86_64 x86); fi
  for abi in "${abis[@]}"; do
    case "$abi" in
      arm64-v8a) arch=arm64; triple=aarch64-linux-android ;;
      armeabi-v7a) arch=arm; triple=armv7a-linux-androideabi ;;
      x86_64) arch=amd64; triple=x86_64-linux-android ;;
      x86) arch=386; triple=i686-linux-android ;;
    esac
    mkdir -p "$output/$abi"
    compiler=
    if [[ "$target" == android ]]; then
      printf 'Building audit proof verifier and prover: %s (API 23, 16 KB ELF alignment)\n' "$abi"
      compiler="$toolchain/${triple}23-clang"
      [[ -x "$compiler" ]] || { printf 'Configured NDK compiler is missing: %s\n' "$compiler" >&2; exit 1; }
    else
      printf 'Building patched BN254 tests for Linux: %s\n' "$abi"
    fi
    source_dir=$native_source; mod=readonly
    if [[ "$arch" != amd64 ]]; then
      source_dir="$scratch/$arch"; mod=vendor
      mkdir "$source_dir"
      cp -R go.mod go.sum cmd internal "$source_dir/"
      GOWORK=off "$go" -C "$source_dir" mod vendor
      vendor="$source_dir/vendor/github.com/consensys"
      grep -Fxq '# github.com/consensys/gnark v0.14.0' "$source_dir/vendor/modules.txt"
      grep -Fxq '# github.com/consensys/gnark-crypto v0.19.2' "$source_dir/vendor/modules.txt"
      if [[ "$arch" == arm || "$arch" == 386 ]]; then
        patch -s -f -F 0 -d "$vendor/gnark" -p1 < "$native_source/patches/bn254-solver-32bit.patch"
      fi
      if [[ "$arch" == arm || "$arch" == arm64 ]]; then
        patch -s -f -F 0 -d "$vendor/gnark-crypto" -p1 < "$native_source/patches/bn254-public-g2.patch"
        patch -s -f -F 0 -d "$vendor/gnark-crypto" -p1 < "$native_source/patches/bn254-point-schedule.patch"
      fi
      if [[ "$arch" == arm ]]; then
        if [[ "$target" == linux ]]; then
          python3 "$native_source/patches/armv7_bn254.py" "$source_dir" --linux-check
        else
          python3 "$native_source/patches/armv7_bn254.py" "$source_dir"
        fi
      fi
    fi
    if [[ "$mode" != android ]]; then
      # Run on the matching device (Android) or under QEMU (Linux) with -test.run '^TestBN254'.
      args=(test -c -o "$output/$abi/bn254.test" ./internal/prover)
    else
      args=(build -buildmode=c-shared -ldflags '-s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,common-page-size=16384'
            -o "$output/$abi/libclairveil_audit_verifier.so" ./cmd/jni)
    fi
    GOWORK=off CGO_ENABLED="$cgo" GOOS="$target" GOARCH="$arch" GOARM=7 CC="$compiler" \
      "$go" -C "$source_dir" "${args[0]}" -mod="$mod" -trimpath -buildvcs=false "${args[@]:1}"
    if [[ "$mode" == linux-arm-test && "$arch" == arm ]]; then
      # Refuse to pass the CI gate by silently testing the generic Go fallback.
      "$go" tool nm "$output/$abi/bn254.test" | awk '
        $3 ~ /\/bn254\/(fp|fr)\.mont(Rotate|Square)ARM(\.abi0)?$/ { sub(/\.abi0$/, "", $3); found[$3] = 1 }
        END { for (symbol in found) count++; if (count != 4) { print "Missing ARMv7 BN254 assembly kernels" > "/dev/stderr"; exit 1 } }
      '
    fi
  done
else
  printf 'Unknown native build mode.\n' >&2
  exit 1
fi
