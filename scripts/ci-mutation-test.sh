#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$script_dir/.." && pwd)
cd "$repo_root"
evidence=$(realpath -m "${1:-build/ci-mutation}")
mkdir -p "$evidence"
scripts/ci-source-evidence.sh "$evidence"
: > "$evidence/summary.txt"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT

run_mutation() {
    local name=$1
    local file=$2
    local old=$3
    local new=$4
    shift 4
    local dir="$tmp/$name"
    local tests=()
    local test_class
    mkdir -p "$dir"
    if git rev-parse --is-inside-work-tree > /dev/null 2>&1; then
        git ls-files -z | tar --null --files-from=- -cf - | tar -xf - -C "$dir"
    else
        tar \
            --exclude='.git' \
            --exclude='.gradle' \
            --exclude='build' \
            --exclude='local.properties' \
            --exclude='.idea' \
            --exclude='*.iml' \
            --exclude='__pycache__' \
            --exclude='*.pyc' \
            --exclude='SOURCE_REVISION' \
            -cf - . | tar -xf - -C "$dir"
    fi
    python3 -c 'from pathlib import Path; import sys; path = Path(sys.argv[1]); text = path.read_text(); old = sys.argv[2]; count = text.count(old); assert count == 1, f"mutation anchor count: {count}"; path.write_text(text.replace(old, sys.argv[3]))' \
        "$dir/$file" "$old" "$new"
    for test_class in "$@"; do
        tests+=(--tests "$test_class")
    done
    if (
        cd "$dir"
        gradle --init-script ci/maven-central-mirror.init.gradle \
            --no-daemon \
            "-Dorg.gradle.jvmargs=-Xmx${GRADLE_DAEMON_XMX:-1536m} -Dfile.encoding=UTF-8" \
            -Pkotlin.compiler.execution.strategy=in-process \
            :core:test "${tests[@]}" --max-workers "${MAX_WORKERS:-2}" --rerun-tasks --stacktrace
    ) > "$evidence/$name.log" 2>&1; then
        printf 'FAIL %s mutation survived\n' "$name" | tee -a "$evidence/summary.txt" >&2
        return 1
    fi
    python3 - "$dir/core/build/test-results/test" > "$evidence/$name-results.txt" <<'PY'
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

result_dir = Path(sys.argv[1])
files = sorted(result_dir.glob("TEST-*.xml"))
assert files, f"no JUnit XML in {result_dir}"
tests = 0
failures = 0
errors = 0
for path in files:
    suite = ET.parse(path).getroot()
    tests += int(suite.attrib.get("tests", "0"))
    failures += int(suite.attrib.get("failures", "0"))
    errors += int(suite.attrib.get("errors", "0"))
assert tests > 0, "mutation failed before executing tests"
assert failures + errors > 0, "Gradle failed without a JUnit failure or error"
print(f"junit_xml={len(files)} tests={tests} failures={failures} errors={errors}")
PY
    cat "$evidence/$name-results.txt"
    printf 'PASS %s tests failed as required\n' "$name" | tee -a "$evidence/summary.txt"
}

run_mutation \
    remote-policy \
    core/src/main/java/de/pandale/den/android/core/DenListJson.kt \
    'remote = row.nullableBoolean("remote") ?: false,' \
    'remote = false,' \
    de.pandale.den.android.core.DenListJsonTest \
    de.pandale.den.android.core.DenListJsonPropertyTest \
    de.pandale.den.android.core.SessionCatalogTest

run_mutation \
    client-request-route \
    core/src/main/java/de/pandale/den/android/core/ClientRequest.kt \
    '"close" -> parseClose(root)' \
    '"close" -> parseFocusTab(root)' \
    de.pandale.den.android.core.ClientRequestTest \
    de.pandale.den.android.core.ClientRequestPropertyTest

run_mutation \
    route-frame-type \
    core/src/main/java/de/pandale/den/android/core/RouteBridgeCodec.kt \
    'val type = FrameType.fromCode(header[0].toInt() and 0xff)' \
    'val type = FrameType.DATA' \
    de.pandale.den.android.core.RouteBridgeCodecTest \
    de.pandale.den.android.core.RouteBridgeCodecPropertyTest

printf 'Source revision: %s\n' "$(cat "$evidence/source-revision.txt")" >> "$evidence/summary.txt"
printf 'Worktree diff SHA-256: %s\n' "$(cat "$evidence/worktree-sha256.txt")" >> "$evidence/summary.txt"
printf 'Mirror SHA-256: %s\n' "$(cat "$evidence/mirror-sha256.txt")" >> "$evidence/summary.txt"
