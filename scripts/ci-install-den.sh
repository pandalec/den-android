#!/usr/bin/env bash
set -euo pipefail

version=${1:?Usage: ci-install-den.sh VERSION DESTINATION [ZMX_VERSION]}
destination=$(realpath -m "${2:?Usage: ci-install-den.sh VERSION DESTINATION [ZMX_VERSION]}")
zmx_version=${3:-1.0.2}
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    printf 'Invalid den version: %s\n' "$version" >&2
    exit 2
fi
if [[ ! "$zmx_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    printf 'Invalid zmx version: %s\n' "$zmx_version" >&2
    exit 2
fi
case "$destination" in
    *[!A-Za-z0-9_./-]*)
        printf 'Destination contains unsupported characters\n' >&2
        exit 2
        ;;
esac
if [ -e "$destination" ]; then
    printf 'Destination already exists: %s\n' "$destination" >&2
    exit 2
fi
test -d "$(dirname "$destination")"
asset="den-v${version}-linux-amd64.tar.gz"
zmx_asset="zmx-${zmx_version}-linux-x86_64.tar.gz"
base="https://github.com/pandalec/den/releases/download/v${version}"
zmx_base="https://github.com/neurosnap/zmx/releases/download/v${zmx_version}"
tmp=$(mktemp -d)
staging=""
cleanup() {
    rm -rf -- "$tmp"
    if [ -n "$staging" ] && [ -d "$staging" ]; then
        rm -rf -- "$staging"
    fi
}
trap cleanup EXIT
cd "$tmp"
curl -fL --retry 3 --connect-timeout 15 "$base/checksums.txt" -o checksums.txt
curl -fL --retry 3 --connect-timeout 15 "$base/$asset" -o "$asset"
grep -F "$asset" checksums.txt > archive.sha256
test "$(wc -l < archive.sha256)" -eq 1
sha256sum -c archive.sha256
curl -fL --retry 3 --connect-timeout 15 "$zmx_base/$zmx_asset" -o "$zmx_asset"
curl -fL --retry 3 --connect-timeout 15 "$zmx_base/$zmx_asset.sha256" -o "$zmx_asset.sha256"
expected=$(cut -d ' ' -f1 "$zmx_asset.sha256")
actual=$(sha256sum "$zmx_asset" | cut -d ' ' -f1)
[[ "$expected" =~ ^[0-9a-f]{64}$ ]]
test "$actual" = "$expected"
mkdir den zmx
tar -xzf "$asset" -C den
tar -xzf "$zmx_asset" -C zmx
staging=$(mktemp -d "${destination}.tmp.XXXXXX")
install -m 755 "den/den-v${version}-linux-amd64/den" "$staging/den"
install -m 755 "den/den-v${version}-linux-amd64/dend" "$staging/dend"
mapfile -t zmx_candidates < <(find zmx -type f -name zmx -print)
test "${#zmx_candidates[@]}" -eq 1
install -m 755 "${zmx_candidates[0]}" "$staging/zmx"
test "$("$staging/den" --version)" = "den $version"
zmx_reported=$("$staging/zmx" version)
test -n "$zmx_reported"
printf '%s\n' "${zmx_reported%%$'\n'*}"
{
    printf 'den_version=%s\n' "$version"
    printf 'zmx_version=%s\n' "$zmx_version"
    printf 'den_archive_sha256=%s\n' "$(sha256sum "$asset" | cut -d ' ' -f1)"
    printf 'zmx_archive_sha256=%s\n' "$actual"
} > "$staging/install-evidence.txt"
chmod 644 "$staging/install-evidence.txt"
mv -T "$staging" "$destination"
staging=""
