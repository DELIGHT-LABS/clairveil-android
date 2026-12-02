#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${GROUP:?Missing JitPack group}" "${ARTIFACT:?Missing JitPack artifact}" "${VERSION:?Missing JitPack version}"
[[ "${JITPACK:-}" == true ]] || { echo "This installer runs on JitPack." >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fetch() {
    curl -fsSL --retry 3 --connect-timeout 15 "$1" -o "$tmp/$2"
    printf '%s  %s\n' "$3" "$tmp/$2" | sha256sum --check --status
}

# JitPack's Linux image need not contain the Go toolchain used by the native verifier.
go_version=1.25.13
[[ "$(awk '$1 == "go" { print $2 }' clairveil/native/auditverifier/go.mod)" == "$go_version" ]]
if [[ "$(go env GOVERSION 2>/dev/null || true)" != "go$go_version" ]]; then
    [[ "$(uname -sm)" == "Linux x86_64" ]] || { echo "Install Go $go_version on this architecture." >&2; exit 1; }
    fetch "https://dl.google.com/go/go$go_version.linux-amd64.tar.gz" go.tgz 39042a078ea9ceebe3ecda4a7188f0f5b96e14a071d27923ba7f40b456e85ae3
    tar -xzf "$tmp/go.tgz" -C "$tmp"
    export PATH="$tmp/go/bin:$PATH"
fi
export CLAIRVEIL_GO="$(command -v go)" GOTOOLCHAIN=local

ndk=27.0.12077973
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?Missing Android SDK}}"
if [[ ! -f "$sdk/platforms/android-36/android.jar" || ! -f "$sdk/ndk/$ndk/source.properties" || ! -d "$sdk/build-tools/35.0.0" ]]; then
    manager="$sdk/cmdline-tools/latest/bin/sdkmanager"
    if [[ ! -x "$manager" ]]; then
        fetch https://dl.google.com/android/repository/commandlinetools-linux-12266719_latest.zip cli.zip 3fab261d5219d582321db0c5670b3bbafd563096bce3f6277eb358807fc15f6e
        unzip -q "$tmp/cli.zip" -d "$tmp"
        manager="$tmp/cmdline-tools/bin/sdkmanager"
    fi
    if [[ ! -w "$sdk" ]]; then
        sdk="$HOME/.cache/clairveil-android/sdk"
        mkdir -p "$sdk"
    fi
    # Limit license prompts to the requested SDK packages on the isolated builder.
    (set +o pipefail; yes | "$manager" --sdk_root="$sdk" "platforms;android-36" "build-tools;35.0.0" "ndk;$ndk")
fi
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
(cd clairveil/native/auditverifier && "$CLAIRVEIL_GO" mod download)
./gradlew --no-daemon --console=plain --max-workers=2 :clairveil:verifyAuditVerifierBinaries :clairveil:publishReleasePublicationToMavenLocal "$@"
