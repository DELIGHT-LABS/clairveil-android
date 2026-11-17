#!/usr/bin/env bash
set -euo pipefail
upstream="${1:?Usage: bash tools/generate-real-proof-fixture.sh /path/to/clairveil}"
[[ "$(git -C "$upstream" rev-parse 'v0.6.1^{commit}')" == "fad307abddd0daa1c880f2e423668f5c58a0e578" ]]
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
temporary="$(mktemp -d "${TMPDIR:-/tmp}/clairveil-real-proof.XXXXXX")"
trap 'rm -rf "$temporary"' EXIT
git -C "$upstream" archive v0.6.1 | tar -x -C "$temporary"
mkdir -p "$temporary/cmd/android-real-proof-fixture"
cp "$root/tools/real-proof-fixture/main.go" "$temporary/cmd/android-real-proof-fixture/main.go"
cd "$temporary"
GOMAXPROCS="${GOMAXPROCS:-4}" GOMEMLIMIT="${GOMEMLIMIT:-4GiB}" go run ./cmd/android-real-proof-fixture \
  "$root/clairveil/build/v2-witness-checks" \
  "$root/clairveil/build/real-proof-artifacts-v061" \
  "$root/clairveil/src/test/resources/conformance/privacy_groth16_v2_go_v0_6_1.json"
