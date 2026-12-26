import argparse
import hashlib
import json
import re
import subprocess
import sys
import time
from pathlib import Path

PACKAGE = "de.pandale.den.android"
TEST_PACKAGE = "de.pandale.den.android.test"
RUNNER = "de.pandale.den.android.test/androidx.test.runner.AndroidJUnitRunner"
WORKFLOW = "de.pandale.den.android.DenEmulatorAcceptanceTest"
SUITES = [
    ("workflow-listing", f"{WORKFLOW}#listingTakeoverTabSwitchAndExplicitDetach", 1),
    ("workflow-fzf-picker", f"{WORKFLOW}#fzfPickerOpensWorkspaceAndRoutesInput", 1),
    ("workflow-fzf-cancel", f"{WORKFLOW}#fzfPickerCancelReturnsToWorkspaceList", 1),
    ("workflow-two-tabs", f"{WORKFLOW}#rootAndTwoTabsFitWindowWithoutScrolling", 1),
    ("workflow-tool-picker", f"{WORKFLOW}#toolPickerOpensConfiguredTabAndReusesIt", 1),
    ("workflow-neovim-tool", f"{WORKFLOW}#neovimLeaderGgOpensConfiguredToolTab", 1),
    ("workflow-image-clipboard", f"{WORKFLOW}#imageClipboardRoundTripsThroughRemoteWaylandAndAndroid", 1),
    ("workflow-menu", f"{WORKFLOW}#overflowMenuListsAndRunsWorkspaceActions", 1),
    ("workflow-reconnect", f"{WORKFLOW}#reconnectPreservesIdentitiesAndTabs", 1),
    ("workflow-auto-reconnect", f"{WORKFLOW}#autoReconnectRestoresSelectedTabAfterActivityReload", 1),
    ("workflow-restore-gate", f"{WORKFLOW}#autoReconnectStaysOnConnectWhenLastPageWasNotTabs", 1),
    ("workflow-recents-resume", f"{WORKFLOW}#staleRouteReconnectsAutomaticallyAfterRecents", 1),
    ("workflow-lock-resume", f"{WORKFLOW}#staleRouteReconnectsAutomaticallyAfterLockUnlock", 1),
    ("reconnect-store", "de.pandale.den.android.DenReconnectStoreAcceptanceTest", 1),
    ("workflow-corrupt-reconnect", f"{WORKFLOW}#corruptAutoReconnectShowsErrorAndRetainsPayload", 1),
    ("workflow-theme", f"{WORKFLOW}#themeSelectionChangesColorsAndPersistsAfterActivityReload", 1),
    ("workflow-terminal-settings", f"{WORKFLOW}#terminalSettingsApplyToExistingEmulatorAndPersist", 1),
    ("workflow-terminal-theme-mode", f"{WORKFLOW}#terminalThemeModeChangesExistingEmulatorAndFollowsSystem", 1),
    ("workflow-terminal-font", f"{WORKFLOW}#terminalNerdFontRendersGlyphAndPersists", 1),
    ("workflow-host-key-rejection", f"{WORKFLOW}#wrongPinnedHostKeyShowsVisibleError", 1),
    ("workflow-host-close", f"{WORKFLOW}#hostCloseRequestCausesVisibleAutoDetach", 1),
    ("workflow-status-row", f"{WORKFLOW}#terminalStatusMessagesStayOutOfTerminalView", 1),
    ("workflow-terminal-direct", f"{WORKFLOW}#terminalKeysPasteAndResizeReachRemoteShell", 1),
    ("workflow-extra-keys", f"{WORKFLOW}#extraKeysEditRemoteShellInput", 1),
    ("workflow-extra-keys-layout", f"{WORKFLOW}#extraKeysLayoutPersistsAndControlsTerminalRow", 1),
    ("workflow-keyboard-insets", f"{WORKFLOW}#keyboardOpeningKeepsExtraKeysVisibleAndShrinksRemoteRows", 1),
    ("workflow-page-gestures", f"{WORKFLOW}#terminalPageGesturesReachRemoteApplication", 1),
    ("workflow-mouse-wheel", f"{WORKFLOW}#terminalMouseWheelGesturesReachRemoteApplication", 1),
    ("workflow-mouse-click", f"{WORKFLOW}#terminalMouseClickGesturesReachRemoteApplication", 1),
    ("workflow-vibe-click", f"{WORKFLOW}#vibeTouchClickOpensModePicker", 1),
    ("workflow-long-press-copy", f"{WORKFLOW}#terminalLongPressSelectionStillCopiesWithoutMouseMode", 1),
    ("workflow-local-scrollback", f"{WORKFLOW}#terminalCenterSwipeKeepsLocalScrollbackWithoutMouseMode", 1),
    ("workflow-menu-workspaces-refresh", f"{WORKFLOW}#menuWorkspacesKeepsSessionAndRefreshListsNewWorkspace", 1),
    ("workflow-tab-overview", f"{WORKFLOW}#tabOverviewSelectsTabDismissesAndRoutesInput", 1),
    ("termlib", "de.pandale.den.android.DenTermlibEmulatorTest", 6),
    ("clipboard", "de.pandale.den.android.DenClipboardAcceptanceTest", 3),
    ("password-form", "de.pandale.den.android.DenPasswordFormAcceptanceTest", 7),
    ("known-hosts", "de.pandale.den.android.DenKnownHostAcceptanceTest", 1),
    ("host-key-prompt", "de.pandale.den.android.DenHostKeyPromptAcceptanceTest", 2),
    ("password-transport", "de.pandale.den.android.DenPasswordTransportAcceptanceTest", 3),
]
SECRET_PATTERNS = {
    "openssh-private-key": b"-----BEGIN OPENSSH PRIVATE KEY-----",
    "rsa-private-key": b"-----BEGIN RSA PRIVATE KEY-----",
    "ec-private-key": b"-----BEGIN EC PRIVATE KEY-----",
    "password-property": b"passwordBase64=",
    "private-key-property": b"privateKeyBase64=",
    "password-environment": b"DEN_SSH_TEST_PASSWORD=",
}


def run_process(args, timeout, log_path):
    started = time.monotonic()
    process = subprocess.Popen(
        args,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    timed_out = False
    try:
        output, _ = process.communicate(timeout=timeout)
    except subprocess.TimeoutExpired:
        timed_out = True
        process.kill()
        output, _ = process.communicate()
    log_path.write_text(output)
    return {
        "returncode": process.returncode,
        "timed_out": timed_out,
        "output": output,
        "duration": round(time.monotonic() - started, 3),
    }


def adb_command(adb, args, timeout=60):
    return subprocess.run(
        [adb, *args],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
        timeout=timeout,
    )


def require_adb(adb, args, timeout=60):
    result = adb_command(adb, args, timeout)
    if result.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {result.stdout.strip()}")
    return result.stdout


def force_stop(adb):
    adb_command(adb, ["shell", "am", "force-stop", PACKAGE])
    adb_command(adb, ["shell", "am", "force-stop", TEST_PACKAGE])


def uninstall_package(adb, package):
    packages = require_adb(adb, ["shell", "pm", "list", "packages"])
    if f"package:{package}" in packages.splitlines():
        require_adb(adb, ["uninstall", package], 120)


def install_config(adb, source, name):
    temporary = f"/data/local/tmp/{name}"
    destination = f"/data/user/0/{PACKAGE}/files/{name}"
    require_adb(adb, ["shell", "run-as", PACKAGE, "mkdir", "-p", f"/data/user/0/{PACKAGE}/files"])
    require_adb(adb, ["push", str(source), temporary])
    require_adb(adb, ["shell", "chmod", "644", temporary])
    require_adb(adb, ["shell", "run-as", PACKAGE, "cp", temporary, destination])
    require_adb(adb, ["shell", "run-as", PACKAGE, "ls", f"files/{name}"])


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as input_file:
        for chunk in iter(lambda: input_file.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def run_instrumentation(adb, evidence, name, class_name, expected):
    force_stop(adb)
    result = run_process(
        [
            adb,
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "class",
            class_name,
            RUNNER,
        ],
        180,
        evidence / f"{name}.log",
    )
    match = re.search(r"OK \((\d+) tests?\)", result["output"])
    passed = (
        result["returncode"] == 0
        and not result["timed_out"]
        and "FAILURES!!!" not in result["output"]
        and match is not None
        and int(match.group(1)) == expected
    )
    return {
        "name": name,
        "expected": expected,
        "passed": passed,
        "duration": result["duration"],
        "log": f"{name}.log",
        "returncode": result["returncode"],
        "timed_out": result["timed_out"],
    }


def run_ime(adb, evidence, driver):
    force_stop(adb)
    ime_evidence = evidence / "terminal-ime"
    result = run_process(
        [
            sys.executable,
            str(driver),
            "--adb",
            adb,
            "--evidence",
            str(ime_evidence),
            "--timeout",
            "240",
        ],
        270,
        evidence / "terminal-ime.log",
    )
    result_path = ime_evidence / "result.txt"
    result_text = result_path.read_text() if result_path.is_file() else ""
    passed = result["returncode"] == 0 and "success=True" in result_text
    return {
        "name": "terminal-ime",
        "expected": 1,
        "passed": passed,
        "duration": result["duration"],
        "log": "terminal-ime.log",
        "returncode": result["returncode"],
        "timed_out": result["timed_out"],
    }


def pull_screenshots(adb, evidence):
    destination = evidence / "screenshots"
    result = adb_command(
        adb,
        [
            "pull",
            f"/sdcard/Android/data/{PACKAGE}/files/den-e2e-evidence",
            str(destination),
        ],
        60,
    )
    (evidence / "screenshot-pull.log").write_text(result.stdout)
    for name in (
        "den-secure-password.png",
        "den-secure-passphrase.png",
        "den-secure-private-key.png",
        "den-password-typed.png",
        "den-private-key-typed.png",
    ):
        adb_command(adb, ["pull", f"/data/local/tmp/{name}", str(destination / name)], 60)
    return result.returncode == 0


def secret_scan(evidence):
    findings = []
    for path in sorted(evidence.rglob("*")):
        if not path.is_file() or path.suffix not in (".log", ".txt", ".json", ".xml"):
            continue
        data = path.read_bytes()
        for name, pattern in SECRET_PATTERNS.items():
            if pattern in data:
                findings.append({"file": str(path.relative_to(evidence)), "pattern": name})
    return findings


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--app-apk", type=Path, required=True)
    parser.add_argument("--test-apk", type=Path, required=True)
    parser.add_argument("--config", type=Path, required=True)
    parser.add_argument("--password-config", type=Path, required=True)
    parser.add_argument("--ime-driver", type=Path, required=True)
    parser.add_argument("--evidence", type=Path, required=True)
    args = parser.parse_args()
    evidence = args.evidence.expanduser().resolve()
    evidence.mkdir(parents=True, exist_ok=True)
    adb = args.adb
    app_sha256 = sha256(args.app_apk)
    test_sha256 = sha256(args.test_apk)
    (evidence / "apk-sha256.txt").write_text(
        f"{app_sha256}  app-debug.apk\n{test_sha256}  app-debug-androidTest.apk\n"
    )

    force_stop(adb)
    uninstall_package(adb, TEST_PACKAGE)
    uninstall_package(adb, PACKAGE)
    require_adb(adb, ["install", str(args.app_apk)], 180)
    require_adb(adb, ["install", str(args.test_apk)], 180)
    install_config(adb, args.config, "den-e2e.properties")
    install_config(adb, args.password_config, "den-password-e2e.properties")

    results = [
        run_instrumentation(adb, evidence, name, class_name, expected)
        for name, class_name, expected in SUITES
    ]
    results.append(run_ime(adb, evidence, args.ime_driver))
    screenshots_pulled = pull_screenshots(adb, evidence)
    findings = secret_scan(evidence)
    (evidence / "secret-scan.json").write_text(json.dumps(findings, indent=2) + "\n")
    expected_total = sum(result["expected"] for result in results)
    passed_total = sum(result["expected"] for result in results if result["passed"])
    success = all(result["passed"] for result in results) and not findings
    summary = {
        "success": success,
        "package": PACKAGE,
        "app_sha256": app_sha256,
        "test_sha256": test_sha256,
        "tests_expected": expected_total,
        "tests_passed": passed_total,
        "screenshots_pulled": screenshots_pulled,
        "secret_findings": findings,
        "suites": results,
    }
    (evidence / "results.json").write_text(json.dumps(summary, indent=2) + "\n")
    lines = [
        f"{'PASS' if result['passed'] else 'FAIL'} {result['name']} "
        f"({result['duration']}s)"
        for result in results
    ]
    lines.append(
        f"success={str(success).lower()} tests={passed_total}/{expected_total} "
        f"secret-findings={len(findings)}"
    )
    (evidence / "summary.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
