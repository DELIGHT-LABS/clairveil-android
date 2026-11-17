#!/usr/bin/env bash
set -euo pipefail
upstream="${1:?Usage: bash tools/generate-prover-v2-fixture.sh /path/to/clairveil}"
[[ "$(git -C "$upstream" rev-parse 'v0.6.1^{commit}')" == "fad307abddd0daa1c880f2e423668f5c58a0e578" ]]
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
temporary="$(mktemp -d "${TMPDIR:-/tmp}/clairveil-prover-v2.XXXXXX")"
trap 'rm -rf "$temporary"' EXIT
git -C "$upstream" archive v0.6.1 | tar -x -C "$temporary"
mkdir -p "$temporary/cmd/android-prover-v2-fixture"
cp "$root/tools/prover-v2-fixture/main.go" "$temporary/cmd/android-prover-v2-fixture/main.go"
cd "$temporary"
go run ./cmd/android-prover-v2-fixture "${@:2}"
