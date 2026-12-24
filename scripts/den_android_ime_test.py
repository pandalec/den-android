import argparse
import re
import subprocess
import threading
import time
from pathlib import Path

TEST_CLASS = "de.pandale.den.android.DenEmulatorAcceptanceTest#terminalInputFollowsSelectedTabThroughAndroidIme"
RUNNER = "de.pandale.den.android.test/androidx.test.runner.AndroidJUnitRunner"
LOG_TAG = "DenIme"
COMMANDS = {
    "ROOT_FOCUSED": "echo rootimeok",
    "TAB_FOCUSED": "echo tabimeok",
    "RECONNECT_FOCUSED": "echo reconnectok",
}
REFERENCE_WIDTH = 320
REFERENCE_HEIGHT = 640
KEY_POSITIONS = {
    "q": (17, 482),
    "w": (48, 482),
    "e": (79, 482),
    "r": (110, 482),
    "t": (141, 482),
    "y": (172, 482),
    "u": (203, 482),
    "i": (234, 482),
    "o": (265, 482),
    "p": (296, 482),
    "a": (35, 516),
    "s": (66, 516),
    "d": (97, 516),
    "f": (128, 516),
    "g": (159, 516),
    "h": (190, 516),
    "j": (221, 516),
    "k": (252, 516),
    "l": (283, 516),
    "z": (65, 570),
    "x": (96, 570),
    "c": (127, 570),
    "v": (158, 570),
    "b": (189, 570),
    "n": (220, 570),
    "m": (251, 570),
    " ": (160, 615),
    "\n": (291, 615),
}


def run_command(adb, args):
    return subprocess.run(
        [adb, *args],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        check=False,
    )


def display_size(adb):
    result = run_command(adb, ["shell", "wm", "size"])
    matches = re.findall(r"(\d+)x(\d+)", result.stdout)
    if result.returncode != 0 or not matches:
        raise RuntimeError(f"cannot read display size: {result.stdout.strip()}")
    width, height = (int(value) for value in matches[-1])
    return width, height


def send_gboard_command(adb, command, size, screenshot_path):
    width, height = size
    time.sleep(0.5)
    for character in command + "\n":
        position = KEY_POSITIONS.get(character)
        if position is None:
            return f"no Gboard coordinate for {character!r}"
        x = round(position[0] * width / REFERENCE_WIDTH)
        y = round(position[1] * height / REFERENCE_HEIGHT)
        result = run_command(adb, ["shell", "input", "tap", str(x), str(y)])
        if result.returncode != 0:
            return f"tap {character!r} failed: {result.stdout.strip()}"
        time.sleep(0.15)
    time.sleep(2)
    with screenshot_path.open("wb") as output:
        screenshot = subprocess.run(
            [adb, "exec-out", "screencap", "-p"],
            stdout=output,
            stderr=subprocess.PIPE,
            check=False,
        )
    if screenshot.returncode != 0:
        return f"screenshot failed: {screenshot.stderr.decode().strip()}"
    return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--adb", required=True)
    parser.add_argument("--evidence", required=True)
    parser.add_argument("--timeout", type=int, default=180)
    args = parser.parse_args()
    evidence = Path(args.evidence)
    evidence.mkdir(parents=True, exist_ok=True)
    adb = args.adb
    run_command(adb, ["logcat", "-c"])
    logcat_path = evidence / "logcat.log"
    instrument_path = evidence / "instrumentation.log"
    result_path = evidence / "result.txt"
    sent = set()
    errors = []
    lock = threading.Lock()

    try:
        size = display_size(adb)
    except RuntimeError as error:
        result_path.write_text(f"success=False\nerrors={error}\n")
        print(result_path.read_text(), end="")
        return 1

    logcat = subprocess.Popen(
        [adb, "logcat", "-s", LOG_TAG],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )

    def watch_logcat():
        with logcat_path.open("w") as output:
            for line in logcat.stdout:
                output.write(line)
                output.flush()
                for marker, command in COMMANDS.items():
                    with lock:
                        already_sent = marker in sent
                    if marker not in line or already_sent:
                        continue
                    try:
                        error = send_gboard_command(
                            adb,
                            command,
                            size,
                            evidence / f"{marker.lower()}.png",
                        )
                    except Exception as exception:
                        error = str(exception)
                    with lock:
                        sent.add(marker)
                        if error:
                            errors.append(f"{marker}: {error}")

    watcher = threading.Thread(target=watch_logcat, daemon=True)
    watcher.start()
    instrument = subprocess.Popen(
        [
            adb,
            "shell",
            "am",
            "instrument",
            "-w",
            "-r",
            "-e",
            "class",
            TEST_CLASS,
            RUNNER,
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    instrument_lines = []

    def read_instrument():
        for line in instrument.stdout:
            instrument_lines.append(line)

    reader = threading.Thread(target=read_instrument, daemon=True)
    reader.start()
    timed_out = False
    try:
        returncode = instrument.wait(timeout=args.timeout)
    except subprocess.TimeoutExpired:
        timed_out = True
        instrument.kill()
        returncode = instrument.wait()
    reader.join(timeout=5)
    logcat.terminate()
    watcher.join(timeout=5)
    instrument_text = "".join(instrument_lines)
    instrument_path.write_text(instrument_text)
    with lock:
        sent_markers = sorted(sent)
        error_text = "\n".join(errors)
    success = (
        not timed_out
        and returncode == 0
        and "OK (1 test)" in instrument_text
        and "FAILURES!!!" not in instrument_text
        and sent_markers == sorted(COMMANDS)
        and not errors
    )
    result_path.write_text(
        f"success={success}\nreturncode={returncode}\ntimed_out={timed_out}\n"
        f"display={size[0]}x{size[1]}\nsent={','.join(sent_markers)}\nerrors={error_text}\n"
    )
    print(instrument_text, end="")
    print(result_path.read_text(), end="")
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
