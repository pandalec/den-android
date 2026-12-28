#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$script_dir/.." && pwd)
cd "$repo_root"
evidence=$(realpath -m "${1:-build/ci-jvm}")
mkdir -p "$evidence"
scripts/ci-source-evidence.sh "$evidence"
gradle --init-script ci/maven-central-mirror.init.gradle \
    --no-daemon \
    "-Dorg.gradle.jvmargs=-Xmx${GRADLE_DAEMON_XMX:-1536m} -Dfile.encoding=UTF-8" \
    -Pkotlin.compiler.execution.strategy=in-process \
    clean \
    :core:test \
    :app:testDebugUnitTest \
    :app:lintDebug \
    :app:assembleDebug \
    :app:assembleDebugAndroidTest \
    :app:assembleRelease \
    --max-workers "${MAX_WORKERS:-2}" \
    --rerun-tasks \
    --stacktrace 2>&1 | tee "$evidence/gradle.log"
sha256sum \
    app/build/outputs/apk/debug/app-debug.apk \
    app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk \
    app/build/outputs/apk/release/app-release-unsigned.apk \
    > "$evidence/apk-sha256.txt"
for result_dir in \
    core/build/test-results/test \
    app/build/test-results/testDebugUnitTest \
    app/build/reports/lint-results-debug.xml; do
    if [ -e "$result_dir" ]; then
        cp -a "$result_dir" "$evidence/"
    fi
done
{
    printf 'PASS fresh JVM, unit, property, lint, and assembly lane\n'
    printf 'Source revision: %s\n' "$(cat "$evidence/source-revision.txt")"
    printf 'Worktree diff SHA-256: %s\n' "$(cat "$evidence/worktree-sha256.txt")"
    printf 'Mirror SHA-256: %s\n' "$(cat "$evidence/mirror-sha256.txt")"
} > "$evidence/summary.txt"
python3 scripts/ci-secret-scan.py "$evidence"
