#!/usr/bin/env bash
set -euo pipefail
upstream="${1:?Usage: bash tools/generate-runtime-fixture.sh /path/to/clairveil}"
expected="fad307abddd0daa1c880f2e423668f5c58a0e578"
[[ "$(git -C "$upstream" rev-parse 'v0.6.1^{commit}')" == "$expected" ]]
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
temporary="$(mktemp -d "${TMPDIR:-/tmp}/clairveil-runtime.XXXXXX")"
trap 'rm -rf "$temporary"' EXIT
git -C "$upstream" archive v0.6.1 | tar -x -C "$temporary"
mkdir -p "$temporary/x/privacy/crypto/android-runtime-fixture"
cp "$root/tools/runtime-fixture/main.go" "$temporary/x/privacy/crypto/android-runtime-fixture/main.go"
cd "$temporary"
go run ./x/privacy/crypto/android-runtime-fixture "$root/clairveil/src/test/resources/conformance/privacy_fixed_v2_go_v0_6_1.json"
