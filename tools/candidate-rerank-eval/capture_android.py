#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Run the real-device Rime capture and save its report before Gradle cleanup."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from typing import Any


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "io.github.lipiston.rimelince.debug"
REMOTE_REPORT = "files/candidate-rerank-baseline.json"
TEST_METHOD = (
    "org.fcitx.fcitx5.android.core.DirectRimeFrontendTest#captureCandidateRerankCorpus"
)


def _adb(serial: str | None, *arguments: str, timeout: float = 5.0) -> subprocess.CompletedProcess[bytes]:
    command = ["adb"]
    if serial:
        command += ["-s", serial]
    command += list(arguments)
    try:
        return subprocess.run(command, capture_output=True, timeout=timeout, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        return subprocess.CompletedProcess(command, 1, b"", str(error).encode())


def _read_report(serial: str | None, expected_tag: str) -> bytes | None:
    installed = _adb(serial, "shell", "pm", "path", PACKAGE)
    if installed.returncode != 0 or not installed.stdout.strip():
        return None
    result = _adb(serial, "exec-out", "run-as", PACKAGE, "cat", REMOTE_REPORT)
    if result.returncode != 0 or not result.stdout:
        return None
    try:
        report: Any = json.loads(result.stdout)
    except (UnicodeDecodeError, json.JSONDecodeError):
        return None
    if not isinstance(report, dict) or not isinstance(report.get("manifest"), dict):
        return None
    manifest = report["manifest"]
    if manifest.get("formatVersion") != 1 or not isinstance(report.get("cases"), list):
        return None
    device = manifest.get("device")
    if not isinstance(device, dict) or device.get("tag") != expected_tag:
        return None
    return result.stdout


def _clear_previous_report(serial: str | None) -> bool:
    installed = _adb(serial, "shell", "pm", "path", PACKAGE)
    if installed.returncode != 0 or not installed.stdout.strip():
        return True
    result = _adb(serial, "shell", "run-as", PACKAGE, "rm", "-f", REMOTE_REPORT)
    if result.returncode != 0:
        print(result.stderr.decode(errors="replace"), file=sys.stderr)
        return False
    return True


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--device-tag", required=True,
                        help="stable, non-sensitive label, e.g. gm1901-api36")
    parser.add_argument("--serial", help="adb device serial when more than one device is connected")
    parser.add_argument("--output", type=Path, required=True,
                        help="host path for the captured JSON report")
    parser.add_argument("--timeout", type=float, default=600,
                        help="maximum seconds to wait for Gradle and the report (default: 600)")
    parser.add_argument("--correction", choices=("off", "on"), default="off",
                        help="freeze automatic correction (default: off for ordinary Rime menus)")
    args = parser.parse_args()
    if not args.device_tag or len(args.device_tag) > 64 or any(
        not (char.isascii() and (char.isalnum() or char in "_.-")) for char in args.device_tag
    ):
        parser.error("--device-tag must contain 1..64 ASCII letters, digits, '_', '.', or '-'")
    if args.timeout <= 0:
        parser.error("--timeout must be positive")
    if not _clear_previous_report(args.serial):
        print("Cannot clear the previous instrumentation report.", file=sys.stderr)
        return 1

    environment = os.environ.copy()
    if args.serial:
        environment["ANDROID_SERIAL"] = args.serial
    if not environment.get("BUILD_TIMESTAMP"):
        timestamp = subprocess.run(["git", "show", "-s", "--format=%ct", "HEAD"],
                                   cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
        environment["BUILD_TIMESTAMP"] = str(int(timestamp) * 1000)

    command = [
        str(ROOT / "gradlew"),
        "-PbuildABI=arm64-v8a",
        f"-Pandroid.testInstrumentationRunnerArguments.class={TEST_METHOD}",
        f"-Pandroid.testInstrumentationRunnerArguments.candidateRerankDeviceTag={args.device_tag}",
        f"-Pandroid.testInstrumentationRunnerArguments.candidateRerankCorrection={args.correction}",
        ":app:connectedDebugAndroidTest",
    ]
    print("Running the Android candidate capture; the report will be copied before Gradle cleanup.", flush=True)
    try:
        process = subprocess.Popen(command, cwd=ROOT, env=environment)
    except OSError as error:
        print(f"Cannot start Gradle: {error}", file=sys.stderr)
        return 1

    deadline = time.monotonic() + args.timeout
    report = None
    while time.monotonic() < deadline:
        if report is None:
            report = _read_report(args.serial, args.device_tag)
        if process.poll() is not None:
            break
        time.sleep(0.2)

    if process.poll() is None and time.monotonic() >= deadline:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        print("Timed out waiting for the Android test capture.", file=sys.stderr)
        return 1

    exit_code = process.wait()
    if exit_code != 0:
        print(f"Gradle exited with status {exit_code}; capture was not accepted.", file=sys.stderr)
        return exit_code or 1
    if report is None:
        print("Gradle completed but the report was not copied while the test app was installed.",
              file=sys.stderr)
        return 1

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(report)
    print(f"Saved {len(report)} bytes to {args.output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
