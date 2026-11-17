#!/usr/bin/env bash
set -euo pipefail

upstream="${1:?Usage: bash tools/generate-amount128-fixture.sh /path/to/clairveil}"
expected="fad307abddd0daa1c880f2e423668f5c58a0e578"
actual="$(git -C "$upstream" rev-parse 'v0.6.1^{commit}')"
if [[ "$actual" != "$expected" ]]; then
    printf 'Unexpected Clairveil v0.6.1 commit: %s\n' "$actual" >&2
    exit 1
fi
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
temporary="$(mktemp -d "${TMPDIR:-/tmp}/clairveil-amount128.XXXXXX")"
trap 'rm -rf "$temporary"' EXIT
mkdir "$temporary/amount"
git -C "$upstream" show v0.6.1:x/privacy/amount/amount.go > "$temporary/amount/amount.go"
git -C "$upstream" show v0.6.1:x/privacy/amount/amount_test.go > "$temporary/amount/amount_test.go"
cp "$root/tools/amount128-fixture/main.go" "$temporary/main.go"
cd "$temporary"
go mod init clairveil-amount128-reference >&2
go test ./amount >&2
go run .
