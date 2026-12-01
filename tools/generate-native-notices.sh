#!/usr/bin/env bash
set -euo pipefail
output="${1:?Missing generated resources directory}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root/clairveil/native/auditverifier"
go="${CLAIRVEIL_GO:-go}"
destination="$output/META-INF/clairveil-native"
mkdir -p "$destination"
chmod -R u+w "$destination"
cp NOTICE.md "$destination/NOTICE.md"
cp "$root/LICENSE" "$destination/CLAIRVEIL_LICENSE"
cp "$root/NOTICE" "$destination/CLAIRVEIL_NOTICE"
goroot="$("$go" env GOROOT)"
runtime_license="$goroot/LICENSE"
[[ -f "$runtime_license" ]] || runtime_license="$(dirname "$goroot")/LICENSE"
[[ -f "$runtime_license" ]] || { printf 'Go runtime license is missing.\n' >&2; exit 1; }
cp "$runtime_license" "$destination/GO_RUNTIME_LICENSE"
"$go" list -mod=readonly -m -f '{{.Path}}|{{.Dir}}' all | while IFS='|' read -r module directory; do
  [[ -n "$directory" ]] || continue
  name="${module//\//_}"
  for license in "$directory"/LICENSE* "$directory"/LICENCE* "$directory"/COPYING* "$directory"/NOTICE*; do
    [[ -f "$license" ]] || continue
    cp "$license" "$destination/${name}_$(basename "$license")"
  done
done
chmod -R u+w "$destination"
