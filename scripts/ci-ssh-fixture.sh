#!/usr/bin/env bash
set -euo pipefail

action=${1:?Usage: ci-ssh-fixture.sh start|stop|status}
: "${CI_FIXTURE_ROOT:?Set CI_FIXTURE_ROOT}"
: "${CI_FIXTURE_EXPECTED_HOSTNAME:?Set CI_FIXTURE_EXPECTED_HOSTNAME}"
: "${CI_FIXTURE_MARKER:?Set CI_FIXTURE_MARKER}"
: "${CI_FIXTURE_OWNER:?Set CI_FIXTURE_OWNER}"
: "${CI_FIXTURE_ROLE:?Set CI_FIXTURE_ROLE}"
: "${CI_FIXTURE_REQUIRED_DEN:?Set CI_FIXTURE_REQUIRED_DEN}"
root=$(realpath -m "$CI_FIXTURE_ROOT")
port=${CI_FIXTURE_PORT:-2226}
compositor=${CI_FIXTURE_COMPOSITOR:-none}
case "$root" in
    *[!A-Za-z0-9_./-]*)
        printf 'Fixture root contains unsupported characters\n' >&2
        exit 2
        ;;
esac
fixture_path="$root/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
if [ -n "${CI_FIXTURE_EXTRA_PATH:-}" ]; then
    fixture_path="$root/bin:$CI_FIXTURE_EXTRA_PATH:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
fi
case "$fixture_path" in
    *[!A-Za-z0-9_./:-]*)
        printf 'Fixture PATH contains unsupported characters\n' >&2
        exit 2
        ;;
esac
test "$(hostname)" = "$CI_FIXTURE_EXPECTED_HOSTNAME"
grep -qF "owner=$CI_FIXTURE_OWNER role=$CI_FIXTURE_ROLE required-den=$CI_FIXTURE_REQUIRED_DEN observed-den=$CI_FIXTURE_REQUIRED_DEN phase=ready" "$CI_FIXTURE_MARKER"

write_environment() {
    cat > "$root/fixture-environment.sh" <<EOF
export HOME="$root/home"
export XDG_CONFIG_HOME="$root/runtime/config"
export XDG_STATE_HOME="$root/runtime/state"
export XDG_RUNTIME_DIR="$root/runtime"
export XDG_CACHE_HOME="$root/runtime/cache"
export ZMX_DIR="$root/runtime/zmx"
export PATH="$fixture_path"
export WAYLAND_DISPLAY=wayland-1
export GL=none
EOF
    chmod 600 "$root/fixture-environment.sh"
    local name
    local executable
    for name in den dend zmx; do
        case "$name" in
            den) executable=$CI_FIXTURE_DEN_BIN/den ;;
            dend) executable=$CI_FIXTURE_DEN_BIN/dend ;;
            zmx) executable=$CI_FIXTURE_ZMX_BIN ;;
        esac
        printf '%s\n' '#!/bin/sh' ". $root/fixture-environment.sh" "exec $executable \"\$@\"" > "$root/bin/$name"
        chmod 700 "$root/bin/$name"
    done
    cat > "$root/bin/fixture-shell" <<EOF
#!/bin/sh
. $root/fixture-environment.sh
if [ "\${SSH_ORIGINAL_COMMAND+x}" = x ]; then
    exec /bin/sh -c "\$SSH_ORIGINAL_COMMAND"
fi
exec /bin/sh
EOF
    chmod 700 "$root/bin/fixture-shell"
}

start_compositor() {
    local pid
    local attempts
    if [ "$compositor" = none ]; then
        return 0
    fi
    case "$compositor" in
        weston)
            local weston_bin
            . "$root/fixture-environment.sh"
            weston_bin=$(command -v weston)
            nohup "$weston_bin" --backend=headless --socket=wayland-1 --renderer=pixman --fake-seat > "$root/log/compositor.log" 2>&1 < /dev/null &
            pid=$!
            ;;
        *)
            printf 'Unsupported compositor: %s; use weston for a private headless display\n' "$compositor" >&2
            return 2
            ;;
    esac
    printf '%s\n' "$pid" > "$root/compositor.pid"
    attempts=0
    while [ ! -S "$root/runtime/wayland-1" ]; do
        if [ ! -d "/proc/$pid" ]; then
            tail -80 "$root/log/compositor.log" >&2
            return 1
        fi
        if [ "$attempts" -ge 300 ]; then
            printf 'Wayland socket did not appear\n' >&2
            return 1
        fi
        sleep 0.1
        attempts=$((attempts+1))
    done
    . "$root/fixture-environment.sh"
    printf 'ready' | wl-copy --type text/plain
    test "$(wl-paste --type text/plain)" = ready
    readlink "/proc/$pid/exe" > "$root/compositor-executable.txt"
    printf 'compositor=%s\ncompositor_pid=%s\nwayland_socket=%s\n' \
        "$compositor" "$pid" "$root/runtime/wayland-1" > "$root/compositor-identity.txt"
}

start_emulator_tools() {
    local name
    local revision
    local repository
    local vibe_version
    . "$root/fixture-environment.sh"
    for name in git nvim fzf wl-copy wl-paste vibe weston; do
        if ! command -v "$name" > /dev/null 2>&1; then
            printf 'Missing emulator fixture command: %s\n' "$name" >&2
            return 1
        fi
    done
    if [ "$compositor" != weston ]; then
        printf 'Emulator fixture requires the weston compositor\n' >&2
        return 2
    fi
    : "${CI_FIXTURE_DEN_NVIM_REVISION:?Set CI_FIXTURE_DEN_NVIM_REVISION}"
    revision=$CI_FIXTURE_DEN_NVIM_REVISION
    repository=${CI_FIXTURE_DEN_NVIM_REPOSITORY:-https://github.com/pandalec/den.nvim.git}
    if [[ ! "$revision" =~ ^[0-9a-f]{64}$ ]]; then
        printf 'den.nvim revision must contain exactly 64 lowercase hexadecimal characters\n' >&2
        return 2
    fi
    git clone --no-tags "$repository" "$root/runtime/den.nvim"
    git -C "$root/runtime/den.nvim" checkout --detach "$revision"
    test "$(git -C "$root/runtime/den.nvim" rev-parse HEAD)" = "$revision"
    test -f "$root/runtime/den.nvim/lua/den/init.lua"
    {
        printf 'repository=%s\n' "$repository"
        printf 'revision=%s\n' "$revision"
    } > "$root/den-nvim-identity.txt"
    vibe_version=$(vibe --version)
    if [ -n "${CI_FIXTURE_VIBE_VERSION:-}" ]; then
        grep -F "$CI_FIXTURE_VIBE_VERSION" <<< "$vibe_version" > /dev/null
    fi
    {
        printf 'vibe_version=%s\n' "$vibe_version"
        for name in git nvim fzf wl-copy wl-paste vibe weston; do
            printf '%s_path=%s\n' "$name" "$(command -v "$name")"
        done
    } > "$root/emulator-tool-identity.txt"
    chmod 600 "$root/den-nvim-identity.txt" "$root/emulator-tool-identity.txt"
}

start_daemon() {
    local pid
    local attempts
    local ping
    nohup "$root/bin/dend" > "$root/log/dend.log" 2>&1 < /dev/null &
    pid=$!
    printf '%s\n' "$pid" > "$root/daemon.pid"
    attempts=0
    while true; do
        ping=$("$root/bin/den" ping --json 2>/dev/null || true)
        if python3 -c 'import json,sys; data=json.loads(sys.argv[2]); assert data["version"] == sys.argv[1]; assert data["protocol_version"] == 2; assert data["backend"] == "none"; assert data["compositor"] is False' \
            "$CI_FIXTURE_DEN_VERSION" "$ping" 2>/dev/null; then
            printf '%s\n' "$ping" > "$root/daemon-ping.json"
            readlink "/proc/$pid/exe" > "$root/daemon-executable.txt"
            break
        fi
        if [ ! -d "/proc/$pid" ]; then
            tail -80 "$root/log/dend.log" >&2
            return 1
        fi
        if [ "$attempts" -ge 150 ]; then
            printf 'den daemon did not become ready\n' >&2
            return 1
        fi
        sleep 0.1
        attempts=$((attempts+1))
    done
}

start_sshd() {
    local user
    local password
    local client_pub
    local host_key_type
    local host_key_data
    local wrong_host_key
    local sshd_bin
    local sshd_pid
    local config_check
    user=$(id -un)
    ssh-keygen -q -t ed25519 -N '' -C den-android-fixture -f "$root/ssh_host_ed25519_key"
    ssh-keygen -q -t ed25519 -N '' -C den-android-fixture-client -f "$root/id_den_android"
    ssh-keygen -q -t ed25519 -N '' -C den-android-fixture-wrong -f "$root/id_wrong"
    client_pub=$(cat "$root/id_den_android.pub")
    printf '%s\n' "$client_pub" > "$root/authorized_keys"
    chmod 600 "$root/authorized_keys"
    password=$(python3 -c 'import secrets; print(secrets.token_urlsafe(24))')
    printf '%s:%s\n' "$user" "$password" | sudo -n chpasswd
    cat > "$root/sshd_config" <<EOF
Port $port
ListenAddress 0.0.0.0
HostKey $root/ssh_host_ed25519_key
PidFile $root/sshd.pid
AuthorizedKeysFile $root/authorized_keys
AllowUsers $user
PasswordAuthentication yes
KbdInteractiveAuthentication no
ChallengeResponseAuthentication no
UsePAM no
PermitRootLogin no
AllowTcpForwarding yes
AllowAgentForwarding no
X11Forwarding no
PermitTunnel no
PermitUserEnvironment no
PermitUserRC no
PrintMotd no
StrictModes yes
ForceCommand $root/bin/fixture-shell
LogLevel ERROR
SetEnv HOME=$root/home
SetEnv XDG_CONFIG_HOME=$root/runtime/config
SetEnv XDG_STATE_HOME=$root/runtime/state
SetEnv XDG_RUNTIME_DIR=$root/runtime
SetEnv XDG_CACHE_HOME=$root/runtime/cache
SetEnv ZMX_DIR=$root/runtime/zmx
SetEnv PATH=$fixture_path
SetEnv WAYLAND_DISPLAY=wayland-1
SetEnv GL=none
EOF
    chmod 600 "$root/sshd_config"
    sudo -n mkdir -p /run/sshd
    sshd_bin=$(command -v sshd)
    if ! config_check=$(sudo -n "$sshd_bin" -t -f "$root/sshd_config" 2>&1); then
        printf '%s\n' "$config_check" >&2
        return 1
    fi
    if [ -n "$config_check" ]; then
        printf '%s\n' "$config_check" >&2
        return 1
    fi
    sudo -n "$sshd_bin" -f "$root/sshd_config"
    sshd_pid=$(sudo -n cat "$root/sshd.pid")
    ps -p "$sshd_pid" -o args= | grep -F "$root/sshd_config" > /dev/null
    ssh-keyscan -T 5 -p "$port" -t ed25519 127.0.0.1 > "$root/known_hosts" 2>/dev/null
    host_key_type=$(awk '{print $1}' "$root/ssh_host_ed25519_key.pub")
    host_key_data=$(awk '{print $2}' "$root/ssh_host_ed25519_key.pub")
    wrong_host_key=$(cat "$root/id_wrong.pub")
    grep -qF "$host_key_data" "$root/known_hosts"
    chmod 600 "$root/known_hosts"
    {
        printf 'export DEN_SSH_TEST_HOST=%q\n' "${CI_FIXTURE_HOST:-localhost}"
        printf 'export DEN_SSH_TEST_PORT=%q\n' "$port"
        printf 'export DEN_SSH_TEST_USERNAME=%q\n' "$user"
        printf 'export DEN_SSH_TEST_KEY=%q\n' "$root/id_den_android"
        printf 'export DEN_SSH_TEST_WRONG_KEY=%q\n' "$root/id_wrong"
        printf 'export DEN_SSH_TEST_HOST_KEY_TYPE=%q\n' "$host_key_type"
        printf 'export DEN_SSH_TEST_HOST_KEY=%q\n' "$host_key_data"
        printf 'export DEN_SSH_TEST_RUNTIME=%q\n' "$root/runtime"
        printf 'export DEN_SSH_TEST_BIN=%q\n' "$root/bin"
        printf 'export DEN_SSH_TEST_PASSWORD=%q\n' "$password"
        printf 'export DEN_SSH_TEST_PASSPHRASE=%q\n' ''
        printf 'export DEN_SSH_TEST_KNOWN_HOSTS=%q\n' "$root/known_hosts"
        printf 'export DEN_SSH_TEST_EXPECTED_VERSION=%q\n' "$CI_FIXTURE_DEN_VERSION"
    } > "$root/fixture.env"
    chmod 600 "$root/fixture.env"
    (
        . "$root/fixture.env"
        ssh -F /dev/null \
            -i "$DEN_SSH_TEST_KEY" \
            -p "$DEN_SSH_TEST_PORT" \
            -o BatchMode=yes \
            -o ConnectTimeout=10 \
            -o GlobalKnownHostsFile=/dev/null \
            -o IdentitiesOnly=yes \
            -o KbdInteractiveAuthentication=no \
            -o PasswordAuthentication=no \
            -o StrictHostKeyChecking=yes \
            -o UserKnownHostsFile="$DEN_SSH_TEST_KNOWN_HOSTS" \
            "$DEN_SSH_TEST_USERNAME@127.0.0.1" \
            'printf "HOME=%s\n" "$HOME"; printf "XDG_RUNTIME_DIR=%s\n" "$XDG_RUNTIME_DIR"; printf "ZMX_DIR=%s\n" "$ZMX_DIR"; printf "PATH=%s\n" "$PATH"; printf "den_executable=%s\n" "$(command -v den)"; printf "den_version="; den --version'
    ) > "$root/ssh-identity.txt"
    grep -qFx "HOME=$root/home" "$root/ssh-identity.txt"
    grep -qFx "XDG_RUNTIME_DIR=$root/runtime" "$root/ssh-identity.txt"
    grep -qFx "ZMX_DIR=$root/runtime/zmx" "$root/ssh-identity.txt"
    grep -qFx "PATH=$fixture_path" "$root/ssh-identity.txt"
    grep -qFx "den_executable=$root/bin/den" "$root/ssh-identity.txt"
    grep -qFx "den_version=den $CI_FIXTURE_DEN_VERSION" "$root/ssh-identity.txt"
    chmod 600 "$root/ssh-identity.txt"
    CI_FIXTURE_PASSWORD="$password" python3 -c 'import base64,os,sys; from pathlib import Path; root=Path(sys.argv[1]); host,port,user,runtime,bin_dir,host_key,wrong_key=sys.argv[2:]; password=os.environ["CI_FIXTURE_PASSWORD"]; private=base64.b64encode((root/"id_den_android").read_bytes()).decode(); encoded=base64.b64encode(password.encode()).decode(); (root/"den-e2e.properties").write_text(f"host={host}\nport={port}\nusername={user}\nprivateKeyBase64={private}\nhostKey={host_key}\nwrongHostKey={wrong_key}\npassphrase=\nruntimeDir={runtime}\nbinDir={bin_dir}\n"); (root/"den-password-e2e.properties").write_text(f"host={host}\nport={port}\nusername={user}\npasswordBase64={encoded}\nhostKey={host_key}\n"); os.chmod(root/"den-e2e.properties",0o600); os.chmod(root/"den-password-e2e.properties",0o600)' \
        "$root" "${CI_FIXTURE_EMULATOR_HOST:-10.0.2.2}" "$port" "$user" "$root/runtime" "$root/bin" \
        "$host_key_type $host_key_data" "$wrong_host_key"
    {
        printf 'fixture_root=%s\n' "$root"
        printf 'port=%s\n' "$port"
        printf 'den_version=%s\n' "$CI_FIXTURE_DEN_VERSION"
        printf 'daemon_pid=%s\n' "$(cat "$root/daemon.pid")"
        if [ -f "$root/daemon-executable.txt" ]; then
            printf 'daemon_executable=%s\n' "$(cat "$root/daemon-executable.txt")"
        fi
        printf 'sshd_pid=%s\n' "$sshd_pid"
        printf 'ping\n'
        cat "$root/daemon-ping.json"
        cat "$root/ssh-identity.txt"
        if [ -f "$root/compositor-identity.txt" ]; then
            cat "$root/compositor-identity.txt"
        fi
        if [ -f "$root/compositor-executable.txt" ]; then
            printf 'compositor_executable=%s\n' "$(cat "$root/compositor-executable.txt")"
        fi
        if [ -f "$root/den-nvim-identity.txt" ]; then
            cat "$root/den-nvim-identity.txt"
        fi
        if [ -f "$root/emulator-tool-identity.txt" ]; then
            cat "$root/emulator-tool-identity.txt"
        fi
    } > "$root/fixture-identity.txt"
    chmod 600 "$root/fixture-identity.txt"
}

stop_pid() {
    local file=$1
    local expected=$2
    local pid
    local attempts
    local identity
    local identity_ok=0
    if [ ! -f "$file" ]; then
        return 0
    fi
    if [ "$expected" = sshd ]; then
        pid=$(sudo -n cat "$file")
    else
        pid=$(cat "$file")
    fi
    if [[ ! "$pid" =~ ^[0-9]+$ ]] || [ ! -d "/proc/$pid" ]; then
        return 0
    fi
    case "$(cat "/proc/$pid/comm")" in
        "$expected") ;;
        *)
            printf 'Refusing to stop unexpected process %s from %s\n' "$pid" "$file" >&2
            return 1
            ;;
    esac
    if [ "$expected" = sshd ]; then
        identity=$(tr '\0' ' ' < "/proc/$pid/cmdline")
        if grep -F -- "$root/sshd_config" <<< "$identity" > /dev/null; then
            identity_ok=1
        fi
    else
        identity=$(tr '\0' '\n' < "/proc/$pid/environ")
        if grep -qFx "HOME=$root/home" <<< "$identity" &&
            grep -qFx "XDG_RUNTIME_DIR=$root/runtime" <<< "$identity"; then
            identity_ok=1
        fi
        if [ -f "${file%.pid}-executable.txt" ]; then
            if [ "$(readlink "/proc/$pid/exe")" != "$(cat "${file%.pid}-executable.txt")" ]; then
                identity_ok=0
            fi
        fi
    fi
    if [ "$identity_ok" -ne 1 ]; then
        printf 'Refusing to stop process with unverified identity %s from %s\n' "$pid" "$file" >&2
        return 1
    fi
    if [ "$expected" = sshd ]; then
        sudo -n kill -TERM "$pid"
    else
        kill -TERM "$pid"
    fi
    attempts=0
    while [ -d "/proc/$pid" ]; do
        if [ "$attempts" -ge 50 ]; then
            printf 'Process did not stop: %s\n' "$pid" >&2
            return 1
        fi
        sleep 0.1
        attempts=$((attempts+1))
    done
}

start() {
    : "${CI_FIXTURE_DEN_BIN:?Set CI_FIXTURE_DEN_BIN}"
    : "${CI_FIXTURE_DEN_VERSION:?Set CI_FIXTURE_DEN_VERSION}"
    : "${CI_FIXTURE_ZMX_BIN:=$CI_FIXTURE_DEN_BIN/zmx}"
    test "$root" != /
    test -d "$(dirname "$root")"
    if [ -e "$root" ]; then
        printf 'Fixture root already exists: %s\n' "$root" >&2
        return 2
    fi
    test "$CI_FIXTURE_DEN_VERSION" = "$CI_FIXTURE_REQUIRED_DEN"
    test "$("$CI_FIXTURE_DEN_BIN/den" --version)" = "den $CI_FIXTURE_DEN_VERSION"
    test -x "$CI_FIXTURE_ZMX_BIN"
    sudo -n true
    umask 077
    mkdir -p "$root/home" "$root/runtime/config/den" "$root/runtime/state" "$root/runtime/cache" "$root/runtime/zmx" "$root/bin" "$root/log"
    write_environment
    cat > "$root/runtime/config/den/den.toml" <<'EOF'
[screen]
backend = "none"

[remote]
clipboard = true

[[tools]]
name = "lazygit"
cmd = ["sh", "-c", "printf 'TOOL_OK\\n'; exec sh"]

[[tools]]
name = "yazi"
cmd = ["sh", "-c", "printf 'TOOL_OK\\n'; exec sh"]
EOF
    "$root/bin/den" config check "$root/runtime/config/den/den.toml"
    if [ "${CI_FIXTURE_EMULATOR_TOOLS:-0}" = 1 ]; then
        start_emulator_tools
    fi
    trap 'stop' EXIT
    start_compositor
    start_daemon
    start_sshd
    cat "$root/fixture-identity.txt"
    trap - EXIT
}

stop() {
    local recorded_compositor
    local failed=0
    stop_pid "$root/sshd.pid" sshd || failed=1
    stop_pid "$root/daemon.pid" dend || failed=1
    if [ -f "$root/compositor.pid" ]; then
        recorded_compositor=$compositor
        if [ -f "$root/compositor-identity.txt" ]; then
            recorded_compositor=$(sed -n 's/^compositor=//p' "$root/compositor-identity.txt") || failed=1
        fi
        if [ -z "$recorded_compositor" ] || [ "$recorded_compositor" = none ]; then
            printf 'Compositor identity is missing\n' >&2
            failed=1
        else
            stop_pid "$root/compositor.pid" "$recorded_compositor" || failed=1
        fi
    fi
    return "$failed"
}

case "$action" in
    start) start ;;
    stop) stop ;;
    status)
        cat "$root/fixture-identity.txt"
        "$root/bin/den" ping --json
        ;;
    *)
        printf 'Unknown action: %s\n' "$action" >&2
        exit 2
        ;;
esac
