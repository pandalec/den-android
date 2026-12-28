#!/usr/bin/env bash
set -euo pipefail

script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
repo_root=$(cd "$script_dir/.." && pwd)
cd "$repo_root"
: "${DEN_ANDROID_ADB:?Set DEN_ANDROID_ADB to the private adb wrapper}"
: "${DEN_ANDROID_APP_APK:?Set DEN_ANDROID_APP_APK}"
: "${DEN_ANDROID_TEST_APK:?Set DEN_ANDROID_TEST_APK}"
: "${DEN_ANDROID_E2E_CONFIG:?Set DEN_ANDROID_E2E_CONFIG}"
: "${DEN_ANDROID_PASSWORD_CONFIG:?Set DEN_ANDROID_PASSWORD_CONFIG}"
: "${DEN_ANDROID_EXPECTED_HOSTNAME:?Set DEN_ANDROID_EXPECTED_HOSTNAME}"
: "${DEN_ANDROID_ASSIGNMENT_MARKER:?Set DEN_ANDROID_ASSIGNMENT_MARKER}"
test "$(hostname)" = "$DEN_ANDROID_EXPECTED_HOSTNAME"
grep -q 'phase=ready' "$DEN_ANDROID_ASSIGNMENT_MARKER"
evidence=$(realpath -m "${1:-build/ci-emulator}")
mkdir -p "$evidence"
scripts/ci-source-evidence.sh "$evidence"
python3 scripts/den_android_integration.py \
    --adb "$DEN_ANDROID_ADB" \
    --app-apk "$DEN_ANDROID_APP_APK" \
    --test-apk "$DEN_ANDROID_TEST_APK" \
    --config "$DEN_ANDROID_E2E_CONFIG" \
    --password-config "$DEN_ANDROID_PASSWORD_CONFIG" \
    --ime-driver scripts/den_android_ime_test.py \
    --evidence "$evidence" 2>&1 | tee "$evidence/runner.log"
python3 - "$evidence/results.json" <<'PY'
import json
import sys
from pathlib import Path
result = json.loads(Path(sys.argv[1]).read_text())
assert result["success"] is True
assert result["tests_passed"] == result["tests_expected"]
assert result["secret_findings"] == []
assert result["screenshots_pulled"] is True
assert all(suite["passed"] for suite in result["suites"])
print(f"Verified {result['tests_passed']} tests across {len(result['suites'])} suites")
PY
{
    printf '\nPASS complete emulator and IME lane\n'
    printf 'Source revision: %s\n' "$(cat "$evidence/source-revision.txt")"
    printf 'Worktree diff SHA-256: %s\n' "$(cat "$evidence/worktree-sha256.txt")"
    printf 'Mirror SHA-256: %s\n' "$(cat "$evidence/mirror-sha256.txt")"
} >> "$evidence/summary.txt"
python3 scripts/ci-secret-scan.py "$evidence"
