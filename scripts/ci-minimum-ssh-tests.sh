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
    DEN_SSH_TEST_PASSWORD \
    DEN_SSH_TEST_EXPECTED_VERSION; do
    if [ -z "${!name:-}" ]; then
        printf 'Missing required environment name: %s\n' "$name" >&2
        exit 2
    fi
done
test "$DEN_SSH_TEST_EXPECTED_VERSION" = "${MIN_DEN_VERSION:-0.10.15}"
evidence=$(realpath -m "${1:-build/ci-minimum-ssh}")
mkdir -p "$evidence"
scripts/ci-source-evidence.sh "$evidence"
printf 'SSH host: %s\nSSH port: %s\nSSH runtime: %s\nSSH bin: %s\nExpected den version: %s\n' \
    "$DEN_SSH_TEST_HOST" \
    "$DEN_SSH_TEST_PORT" \
    "$DEN_SSH_TEST_RUNTIME" \
    "$DEN_SSH_TEST_BIN" \
    "$DEN_SSH_TEST_EXPECTED_VERSION" \
    > "$evidence/fixture-identity.txt"
gradle --init-script ci/maven-central-mirror.init.gradle \
    --no-daemon \
    "-Dorg.gradle.jvmargs=-Xmx${GRADLE_DAEMON_XMX:-1536m} -Dfile.encoding=UTF-8" \
    -Pkotlin.compiler.execution.strategy=in-process \
    :app:testDebugUnitTest \
    :app:sshMinimumIntegrationTest \
    --max-workers "${MAX_WORKERS:-1}" \
    --rerun-tasks \
    --stacktrace 2>&1 | tee "$evidence/gradle.log"
for result_dir in \
    app/build/test-results/testDebugUnitTest \
    app/build/test-results/sshMinimumIntegrationTest; do
    if [ -e "$result_dir" ]; then
        cp -a "$result_dir" "$evidence/"
    fi
done
{
    printf 'PASS minimum-version real-SSH contract smoke lane\n'
    printf 'Source revision: %s\n' "$(cat "$evidence/source-revision.txt")"
    printf 'Worktree diff SHA-256: %s\n' "$(cat "$evidence/worktree-sha256.txt")"
    printf 'Mirror SHA-256: %s\n' "$(cat "$evidence/mirror-sha256.txt")"
} > "$evidence/summary.txt"
python3 scripts/ci-secret-scan.py "$evidence"
