#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Run the isolated C1-A coverage audit on a device and keep its raw stream.

Gradle removes the test application after ``connectedDebugAndroidTest``; this
wrapper polls the disposable cache while the audit runs, then writes the raw
stream, device/source/APK identity and a versioned per-candidate report before
Gradle cleans up. A non-zero test exit or a stream without its SUMMARY line is
never accepted as evidence.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
from typing import Any


ROOT = Path(__file__).resolve().parents[2]
PACKAGE = "io.github.lipiston.rimelince.debug"
REPORT_DIR = "candidate-rerank-c1-a"
REMOTE_DIR = f"files/{REPORT_DIR}"
TEST_CLASS = (
    "org.fcitx.fcitx5.android.core.CandidateCoverageAuditDeviceTest"
    "#auditedSeedV1CoveragePreservesTheRealSession"
)
TEST_CLASS_INJECTED = (
    "org.fcitx.fcitx5.android.core.CandidateCoverageAuditDeviceTest"
    "#auditedInjectedRequestsCoveragePreservesTheRealSession"
)
TEST_RESULTS = ROOT / "app/build/outputs/androidTest-results/connected"


def build_injected_spec(requests_path: Path) -> dict[str, Any]:
    """Validate a frozen C1-B-v2 request file and build compact ASCII runner args."""
    import re
    raw = requests_path.read_bytes()
    doc = json.loads(raw.decode("utf-8"))
    if (not isinstance(doc, dict) or doc.get("formatVersion") != 1 or
            doc.get("purpose") != "c1b-v2-corpus-homophone-requests" or
            doc.get("frozenBeforeMenuAudit") is not True or
            not isinstance(doc.get("requests"), list) or not doc["requests"]):
        raise ValueError("unsupported frozen C1-B-v2 request file")
    entries = []
    seen_ids = set()
    for req in doc["requests"]:
        cid = req.get("id")
        inp = req.get("input")
        kind = req.get("kind") or "corpus-homophone"
        split = req.get("split") or "train-offline-audit"
        if not isinstance(cid, str) or not re.fullmatch(r"[A-Za-z0-9_-]+", cid):
            raise ValueError(f"invalid request id: {cid!r}")
        if cid in seen_ids:
            raise ValueError(f"duplicate request id: {cid}")
        seen_ids.add(cid)
        if not isinstance(inp, str) or not re.fullmatch(r"[a-z';]{2,24}", inp):
            raise ValueError(f"invalid request input for {cid}: {inp!r}")
        if not isinstance(kind, str) or "," in kind or ";" in kind:
            raise ValueError(f"invalid kind for {cid}: {kind!r}")
        if not isinstance(split, str) or "," in split or ";" in split:
            raise ValueError(f"invalid split for {cid}: {split!r}")
        entries.append(f"{cid},{inp},{kind},{split}")
    return {
        "datasetId": doc["purpose"],
        "datasetSha256": hashlib.sha256(raw).hexdigest(),
        "sourceId": str((doc.get("source") or {}).get("id", "")),
        "generatorSha256": str((doc.get("generator") or {}).get("scriptSha256", "")),
        "count": len(entries),
        "spec": ";".join(entries),
    }


def _adb(serial: str | None, *arguments: str, timeout: float = 10.0) -> subprocess.CompletedProcess[bytes]:
    command = ["adb"]
    if serial:
        command += ["-s", serial]
    command += list(arguments)
    try:
        return subprocess.run(command, capture_output=True, timeout=timeout, check=False)
    except (OSError, subprocess.TimeoutExpired) as error:
        return subprocess.CompletedProcess(command, 1, b"", str(error).encode())


def _mobile(serial: str | None) -> bool:
    result = _adb(serial, "get-state")
    return result.returncode == 0 and result.stdout.strip() == b"device"


def _read_remote(serial: str | None, name: str) -> bytes | None:
    installed = _adb(serial, "shell", "pm", "path", PACKAGE)
    if installed.returncode != 0 or not installed.stdout.strip():
        return None
    result = _adb(serial, "exec-out", "run-as", PACKAGE, "cat", f"{REMOTE_DIR}/{name}")
    if result.returncode != 0 or not result.stdout:
        return None
    # Older adb exec-out can surface a remote cat error on stdout with exit code 0.
    if result.stdout.startswith((b"cat: ", b"run-as: ")) or b"No such file" in result.stdout:
        return None
    return result.stdout


def _clear_remote(serial: str | None) -> bool:
    installed = _adb(serial, "shell", "pm", "path", PACKAGE)
    if installed.returncode != 0 or not installed.stdout.strip():
        return True
    result = _adb(serial, "shell", "run-as", PACKAGE, "rm", "-rf", REMOTE_DIR)
    return result.returncode == 0


def _settings(serial: str | None) -> dict[str, str]:
    keys = [("secure", "default_input_method"), ("secure", "show_ime_with_hard_keyboard"),
            ("system", "screen_off_timeout")]
    result: dict[str, str] = {}
    for namespace, key in keys:
        value = _adb(serial, "shell", "settings", "get", namespace, key)
        result[f"{namespace}/{key}"] = value.stdout.decode(errors="replace").strip()
    return result


def _digest(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def _apk_hashes() -> dict[str, Any]:
    hashes: dict[str, Any] = {}
    for name, directory in (("app", ROOT / "app/build/outputs/apk/debug"),
                            ("androidTest", ROOT / "app/build/outputs/apk/androidTest/debug")):
        metadata = json.loads((directory / "output-metadata.json").read_text())
        elements = metadata["elements"]
        if len(elements) != 1:
            raise SystemExit(f"Unexpected {name} APK count")
        apk = (directory / elements[0]["outputFile"]).resolve()
        hashes[name] = {"file": apk.name, "sha256": _digest(apk), "bytes": apk.stat().st_size}
    return hashes


def _device(serial: str | None) -> dict[str, str]:
    def prop(name: str) -> str:
        result = _adb(serial, "shell", "getprop", name)
        return result.stdout.decode(errors="replace").strip()

    return {
        "model": prop("ro.product.model"),
        "api": prop("ro.build.version.sdk"),
        "abi": prop("ro.product.cpu.abi"),
        "fingerprint": prop("ro.build.fingerprint"),
        "adbSerialSha256": hashlib.sha256((serial or "").encode()).hexdigest()[:16] if serial else "",
    }


def _lince_identity() -> dict[str, Any]:
    for candidate in (ROOT / "app/build/generated/lince-assets/bundled/rime-lince/manifest.json",
                      ROOT / "app/build/generated/direct-assets/bundled/rime-lince/manifest.json"):
        if candidate.is_file():
            manifest = json.loads(candidate.read_text())
            return {
                "manifestSha256": _digest(candidate),
                "commit": manifest.get("commit"),
                "resourceEpoch": manifest.get("resourceEpoch"),
                "defaultSchema": manifest.get("defaultSchema"),
                "schemas": manifest.get("schemas"),
                "sdkLockSha256": _digest(ROOT / "native/rime-sdk.lock.json"),
            }
    raise SystemExit("No generated rime-lince manifest; run :app:assembleDebug first")


def _source_identity() -> dict[str, Any]:
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    diff = subprocess.check_output(["git", "diff", "--binary"], cwd=ROOT)
    untracked = subprocess.check_output(
        ["git", "ls-files", "--others", "--exclude-standard"], cwd=ROOT, text=True).splitlines()
    files = {}
    for name in sorted(untracked):
        path = ROOT / name
        if path.is_file():
            files[name] = _digest(path)
    return {
        "head": head,
        "diffSha256": hashlib.sha256(diff).hexdigest(),
        "untracked": files,
    }


def _gradle_tail(log: Path, lines: int = 40) -> str:
    try:
        return "\n".join(log.read_text(errors="replace").splitlines()[-lines:])
    except OSError:
        return ""


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", help="adb device serial; required when several are attached")
    parser.add_argument("--output-dir", type=Path, required=True,
                        help="host directory for raw stream, report and identity")
    parser.add_argument("--requests-v2", type=Path,
                        help="optional frozen C1-B-v2 request JSON to inject instead of seed-v1")
    parser.add_argument("--timeout", type=float, default=1200, help="overall Gradle deadline in seconds")
    args = parser.parse_args()
    if not _mobile(args.serial):
        print("No usable adb device.", file=sys.stderr)
        return 1
    if not _clear_remote(args.serial):
        print("Cannot clear a previous audit profile.", file=sys.stderr)
        return 1
    output = args.output_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    lines_path = output / "lines.tsv"
    device_identity_path = output / "device-identity.txt"
    log_path = output / "device.log"
    is_v2 = args.requests_v2 is not None
    report_name = "coverage-report-v2.json" if is_v2 else "coverage-report-v1.json"
    dataset_path = args.requests_v2.resolve() if is_v2 else (ROOT / "app/src/androidTest/assets/candidate-rerank/seed-v1.json")
    for stale in (lines_path, device_identity_path, output / report_name):
        stale.unlink(missing_ok=True)
    injected = build_injected_spec(dataset_path) if is_v2 else None
    identity: dict[str, Any] = {
        "purpose": "C1-B-v2 isolated LC1 coverage audit" if is_v2 else "C1-A isolated LC1 coverage audit",
        "source": _source_identity(),
        "dataset": {
            "path": str(args.requests_v2) if is_v2 else "app/src/androidTest/assets/candidate-rerank/seed-v1.json",
            "sha256": injected["datasetSha256"] if injected else _digest(dataset_path),
            **({"sourceId": injected["sourceId"], "generatorSha256": injected["generatorSha256"],
                "cases": injected["count"]} if injected else {}),
        },
        "device": _device(args.serial),
        "lince": _lince_identity(),
        "settingsBefore": _settings(args.serial),
    }
    environment = os.environ.copy()
    if args.serial:
        environment["ANDROID_SERIAL"] = args.serial
    timestamp = subprocess.run(["git", "show", "-s", "--format=%ct", "HEAD"], cwd=ROOT,
                               capture_output=True, text=True, check=True).stdout.strip()
    environment.setdefault("BUILD_TIMESTAMP", str(int(timestamp) * 1000))
    if injected:
        command = [
            str(ROOT / "gradlew"), "-PbuildABI=arm64-v8a",
            f"-Pandroid.testInstrumentationRunnerArguments.class={TEST_CLASS_INJECTED}",
            f"-Pandroid.testInstrumentationRunnerArguments.coverageDatasetId={injected['datasetId']}",
            f"-Pandroid.testInstrumentationRunnerArguments.coverageDatasetSha256={injected['datasetSha256']}",
            f"-Pandroid.testInstrumentationRunnerArguments.coverageCasesSpec={injected['spec']}",
            f"-Pandroid.testInstrumentationRunnerArguments.coverageSourceId={injected['sourceId']}",
            f"-Pandroid.testInstrumentationRunnerArguments.coverageGeneratorSha256={injected['generatorSha256']}",
            ":app:connectedDebugAndroidTest",
        ]
    else:
        command = [
            str(ROOT / "gradlew"), "-PbuildABI=arm64-v8a",
            f"-Pandroid.testInstrumentationRunnerArguments.class={TEST_CLASS}",
            ":app:connectedDebugAndroidTest",
        ]
    identity["command"] = command
    print("Running the isolated C1-A coverage audit on the device.", flush=True)
    with log_path.open("w") as log:
        process = subprocess.Popen(command, cwd=ROOT, env=environment,
                                   stdout=log, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + args.timeout
        captured: dict[str, bytes] = {}
        while process.poll() is None and time.monotonic() < deadline:
            if "lines.tsv" not in captured:
                data = _read_remote(args.serial, "lines.tsv")
                if data and b"SUMMARY\t" in data:
                    captured["lines.tsv"] = data
            if "identity.txt" not in captured:
                data = _read_remote(args.serial, "identity.txt")
                if data and b"device=" in data and b"apkSha256=" in data:
                    captured["identity.txt"] = data
            if len(captured) == 2:
                break
            time.sleep(0.5)
        if process.poll() is None and time.monotonic() >= deadline:
            process.terminate()
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
            identity["timedOut"] = True
        exit_code = process.wait()
        lifeboat = _read_remote(args.serial, "lines.tsv")
        if lifeboat and "lines.tsv" not in captured:
            captured["lines.tsv"] = lifeboat
        lifeboat_identity = _read_remote(args.serial, "identity.txt")
        if lifeboat_identity and b"device=" in lifeboat_identity and b"apkSha256=" in lifeboat_identity \
                and "identity.txt" not in captured:
            captured["identity.txt"] = lifeboat_identity
    identity["gradleExitCode"] = exit_code
    identity["settingsAfter"] = _settings(args.serial)
    identity["settingsRestored"] = identity["settingsBefore"] == identity["settingsAfter"]
    logcat = _adb(args.serial, "logcat", "-d", "-v", "threadtime", timeout=30)
    (output / "logcat.txt").write_bytes(logcat.stdout)
    if "lines.tsv" in captured:
        lines_path.write_bytes(captured["lines.tsv"])
    if "identity.txt" in captured:
        device_identity_path.write_bytes(captured["identity.txt"])
    identity["reportsCaptured"] = sorted(captured)
    if TEST_RESULTS.is_dir():
        (output / "androidTest-results").mkdir(exist_ok=True)
        subprocess.run(["cp", "-a", f"{TEST_RESULTS}/.", str(output / "androidTest-results")],
                       check=False)
    try:
        identity["apk"] = _apk_hashes()
    except (OSError, ValueError, KeyError) as error:
        identity["apkError"] = str(error)
    (output / "identity.json").write_text(json.dumps(identity, ensure_ascii=False, indent=2) + "\n")
    if exit_code != 0:
        print(f"Gradle exited with {exit_code}.\n{_gradle_tail(log_path)}", file=sys.stderr)
        return exit_code or 1
    if not identity["settingsRestored"]:
        print("Device settings were not restored.", file=sys.stderr)
        return 1
    if "lines.tsv" not in captured or b"SUMMARY\t" not in captured["lines.tsv"]:
        print("Coverage stream was not captured before Gradle cleanup.", file=sys.stderr)
        return 1
    if "identity.txt" not in captured:
        print("Device identity was not captured before Gradle cleanup.", file=sys.stderr)
        return 1
    check = subprocess.run([sys.executable, str(ROOT / "tools/check-junit-results.py"),
                            str(TEST_RESULTS)], cwd=ROOT, capture_output=True, text=True)
    identity["junitCheck"] = {"exitCode": check.returncode,
                              "stdout": check.stdout.strip(), "stderr": check.stderr.strip()}
    (output / "identity.json").write_text(json.dumps(identity, ensure_ascii=False, indent=2) + "\n")
    if check.returncode != 0:
        print(f"JUnit result check failed.\n{check.stdout}\n{check.stderr}", file=sys.stderr)
        return check.returncode
    report_path = output / report_name
    audit = subprocess.run([
        sys.executable, str(ROOT / "tools/candidate-rerank-eval/coverage_audit.py"),
        str(lines_path),
        "--dataset", str(dataset_path),
        "--output", str(report_path),
    ], cwd=ROOT, capture_output=True, text=True)
    identity["coverageAudit"] = {"exitCode": audit.returncode,
                                 "stdout": audit.stdout.strip(), "stderr": audit.stderr.strip()}
    (output / "identity.json").write_text(json.dumps(identity, ensure_ascii=False, indent=2) + "\n")
    if audit.returncode != 0:
        print(f"Coverage audit failed.\n{audit.stdout}\n{audit.stderr}", file=sys.stderr)
        return audit.returncode
    print(f"Saved raw stream, identity and report under {output}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
