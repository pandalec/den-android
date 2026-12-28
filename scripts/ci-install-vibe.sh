#!/usr/bin/env bash
set -euo pipefail

version=${1:?Usage: ci-install-vibe.sh VERSION DESTINATION [UV_VERSION] [UV_INSTALLER_SHA256]}
destination=$(realpath -m "${2:?Usage: ci-install-vibe.sh VERSION DESTINATION [UV_VERSION] [UV_INSTALLER_SHA256]}")
uv_version=${3:-0.11.26}
uv_installer_sha256=${4:-92fa9085d24c214bb4445cc1da8c15ca9cca8cffb34726240fa08c5302e94ccc}
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    printf 'Invalid Vibe version: %s\n' "$version" >&2
    exit 2
fi
if [[ ! "$uv_version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    printf 'Invalid uv version: %s\n' "$uv_version" >&2
    exit 2
fi
if [[ ! "$uv_installer_sha256" =~ ^[0-9a-f]{64}$ ]]; then
    printf 'Invalid uv installer SHA-256\n' >&2
    exit 2
fi
root=$destination
case "$root" in
    /*) ;;
    *)
        printf 'Destination must be absolute\n' >&2
        exit 2
        ;;
esac
case "$root" in
    *[!A-Za-z0-9_./-]*)
        printf 'Destination contains unsupported characters\n' >&2
        exit 2
        ;;
esac
if [ -e "$root" ]; then
    printf 'Vibe fixture root already exists: %s\n' "$root" >&2
    exit 2
fi
test -d "$(dirname "$root")"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
curl -fL --retry 3 --connect-timeout 15 \
    "https://astral.sh/uv/$uv_version/install.sh" -o "$tmp/uv-installer.sh"
printf '%s  %s\n' "$uv_installer_sha256" "$tmp/uv-installer.sh" | sha256sum -c -
umask 077
mkdir -p "$root/home" "$root/config" "$root/state" "$root/runtime" "$root/cache" \
    "$root/uv" "$root/tools" "$root/bin" "$root/python" "$root/vibe-home"
export HOME="$root/home"
export XDG_CONFIG_HOME="$root/config"
export XDG_STATE_HOME="$root/state"
export XDG_RUNTIME_DIR="$root/runtime"
export XDG_CACHE_HOME="$root/cache"
export UV_INSTALL_DIR="$root/uv"
export UV_TOOL_DIR="$root/tools"
export UV_TOOL_BIN_DIR="$root/bin"
export UV_PYTHON_INSTALL_DIR="$root/python"
export UV_CACHE_DIR="$root/cache"
export VIBE_HOME="$root/vibe-home"
sh "$tmp/uv-installer.sh" --no-modify-path
test -x "$root/uv/uv"
export PATH="$root/bin:$root/uv:/usr/local/bin:/usr/bin:/bin"
uv tool install --python cpython-3.14+gil "mistral-vibe==$version"
test -x "$root/bin/vibe"
reported=$("$root/bin/vibe" --version)
grep -F "$version" <<< "$reported" > /dev/null
{
    printf 'vibe_version=%s\n' "$reported"
    printf 'requested_version=%s\n' "$version"
    printf 'uv_version=%s\n' "$(uv --version)"
    printf 'uv_installer_sha256=%s\n' "$uv_installer_sha256"
    printf 'vibe_executable=%s\n' "$root/bin/vibe"
} > "$root/install-evidence.txt"
chmod 600 "$root/install-evidence.txt"
printf '%s\n' "$reported"
