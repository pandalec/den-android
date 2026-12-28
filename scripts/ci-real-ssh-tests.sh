#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$script_dir/.." && pwd)
cd "$repo_root"
for name in \
    DEN_SSH_TEST_HOST \
    DEN_SSH_TEST_PORT \
    DEN_SSH_TEST_USERNAME \
    DEN_SSH_TEST_KEY \
    DEN_SSH_TEST_WRONG_KEY \
    DEN_SSH_TEST_HOST_KEY_TYPE \
    DEN_SSH_TEST_HOST_KEY \
    DEN_SSH_TEST_RUNTIME \
    DEN_SSH_TEST_BIN \
    DEN_SSH_TEST_PASSWORD; do
    if [ -z "${!name:-}" ]; then
        printf 'Missing required environment name: %s\n' "$name" >&2
        exit 2
    fi
done
evidence=$(realpath -m "${1:-build/ci-real-ssh}")
mkdir -p "$evidence"
scripts/ci-source-evidence.sh "$evidence"
printf 'SSH host: %s\nSSH port: %s\nSSH runtime: %s\nSSH bin: %s\n' \
    "$DEN_SSH_TEST_HOST" \
    "$DEN_SSH_TEST_PORT" \
    "$DEN_SSH_TEST_RUNTIME" \
    "$DEN_SSH_TEST_BIN" \
    > "$evidence/fixture-identity.txt"
gradle --init-script ci/maven-central-mirror.init.gradle \
    --no-daemon \
    "-Dorg.gradle.jvmargs=-Xmx${GRADLE_DAEMON_XMX:-1536m} -Dfile.encoding=UTF-8" \
    -Pkotlin.compiler.execution.strategy=in-process \
    :app:testDebugUnitTest \
    :app:sshIntegrationTest \
    :app:sshPasswordIntegrationTest \
    --max-workers "${MAX_WORKERS:-1}" \
    --rerun-tasks \
    --stacktrace 2>&1 | tee "$evidence/gradle.log"
for result_dir in \
    app/build/test-results/testDebugUnitTest \
    app/build/test-results/sshIntegrationTest \
    app/build/test-results/sshPasswordIntegrationTest; do
    if [ -e "$result_dir" ]; then
        cp -a "$result_dir" "$evidence/"
    fi
done
{
    printf 'PASS fresh real-SSH key and password lanes\n'
    printf 'Source revision: %s\n' "$(cat "$evidence/source-revision.txt")"
    printf 'Worktree diff SHA-256: %s\n' "$(cat "$evidence/worktree-sha256.txt")"
    printf 'Mirror SHA-256: %s\n' "$(cat "$evidence/mirror-sha256.txt")"
} > "$evidence/summary.txt"
python3 scripts/ci-secret-scan.py "$evidence"
