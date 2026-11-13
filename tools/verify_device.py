#!/usr/bin/env python3
"""Run native tests, cross a host force-stop boundary, and collect screenshots."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", help="adb device serial when more than one device is connected")
options = parser.parse_args()
root = Path(__file__).resolve().parents[1]
adb = [shutil.which("adb") or "adb"] + (["-s", options.serial] if options.serial else [])
output = root / "artifacts" / "device"
output.mkdir(parents=True, exist_ok=True)


def run(*args, timeout=900):
    result = subprocess.run(adb + list(args), capture_output=True, text=True, timeout=timeout)
    print(result.stdout, end="", flush=True)
    if result.returncode:
        raise SystemExit(result.stderr or result.stdout or result.returncode)
    return result.stdout


def tests(classes, name):
    result = run("shell", "am", "instrument", "-w", "-r", "-e", "class", classes,
                 "app.dandelion.reader.test/androidx.test.runner.AndroidJUnitRunner")
    (output / f"{name}.txt").write_text(result)
    # adb itself exits successfully even when the Android runner reports a failure or skip.
    if "OK (" not in result or "FAILURES" in result or "INSTRUMENTATION_STATUS_CODE: -3" in result:
        raise SystemExit(f"Device verification failed or skipped: {name}")


for package, apk in (("app.dandelion.reader", "app/build/outputs/apk/debug/app-debug.apk"),
                     ("app.dandelion.reader.test", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")):
    installed = subprocess.run(adb + ["shell", "pm", "path", package], capture_output=True, text=True, timeout=60)
    base = next((line.removeprefix("package:").strip() for line in installed.stdout.splitlines()
                 if line.startswith("package:") and line.endswith("/base.apk")), None)
    identical = False
    if base:
        remote = subprocess.run(adb + ["shell", "sha256sum", base], capture_output=True, text=True, timeout=60)
        identical = remote.returncode == 0 and bool(remote.stdout.split()) and remote.stdout.split()[0] == hashlib.sha256((root / apk).read_bytes()).hexdigest()
    if identical:
        print(f"Installed APK matches the current build: {package}", flush=True)
    else:
        run("install", "-r", "-t", "--no-streaming", str(root / apk))
tests("app.dandelion.reader.CoreDeviceTest,app.dandelion.reader.ReaderJourneyTest", "native-and-journey")
run("shell", "am", "force-stop", "app.dandelion.reader")
tests("app.dandelion.reader.RestartCheckpointTest", "force-stop-restoration")
for name in ("library-portrait", "reader-continuous", "reader-book", "reader-landscape"):
    png = subprocess.check_output(adb + ["exec-out", "run-as", "app.dandelion.reader", "cat",
                                       f"files/verification/{name}.png"], timeout=60)
    if not png.startswith(b"\x89PNG\r\n\x1a\n"):
        raise SystemExit(f"Invalid screenshot: {name}")
    (output / f"{name}.png").write_bytes(png)
print(f"Device verification and screenshots: {output}")
