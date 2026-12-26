#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Run isolated A2 shadow verification on an attached debug device and summarize results."""
import argparse
import hashlib
import json
import random
import subprocess
import sys
from pathlib import Path

APP_PKG = "io.github.lipiston.rimelince.debug"
TEST_PKG = f"{APP_PKG}.test"
TEST_RUNNER = "androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "org.fcitx.fcitx5.android.core.ConservativePairShadowDeviceTest"
TEST_METHOD = "verifyConservativePairShadowOnDevice"


def run(cmd, check=True, capture=True):
    return subprocess.run(cmd, check=check, text=True, capture_output=capture)


def adb(serial, *args, check=True, capture=True):
    cmd = ["adb"]
    if serial:
        cmd += ["-s", serial]
    cmd += list(args)
    return run(cmd, check=check, capture=capture)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def push_to_cache(serial: str | None, local_file: Path, remote_rel: str):
    tmp = f"/data/local/tmp/a2-push-{local_file.name}"
    adb(serial, "push", str(local_file), tmp)
    try:
        adb(
            serial,
            "shell",
            f"run-as {APP_PKG} mkdir -p cache/a2-shadow-input && "
            f"run-as {APP_PKG} cp {tmp} cache/{remote_rel}",
        )
    finally:
        adb(serial, "shell", f"rm -f {tmp}", check=False)


def percentile(values: list[float], p: int) -> float | None:
    if not values:
        return None
    s = sorted(values)
    idx = max(0, min(len(s) - 1, (len(s) * p + 99) // 100 - 1))
    return round(s[idx], 4)


def cluster_bootstrap_pp(cases: list[dict], key_field: str, applied_field: str, top1_field: str,
                         seed: int = 20261226, draws: int = 10000):
    clusters: dict[str, list[float]] = {}
    for c in cases:
        base_ok = 1.0 if c["baseTop1"] == c["target"] else 0.0
        re_ok = 1.0 if c[top1_field] == c["target"] else 0.0
        clusters.setdefault(c[key_field], []).append(re_ok - base_ok)
    means = [sum(v) / len(v) for v in clusters.values()]
    n = len(means)
    if n < 30:
        return {"clusters": n, "mean_pp": round(100.0 * sum(means) / n, 3) if n else None, "ci95_pp": None}
    rng = random.Random(seed)
    samples = []
    for _ in range(draws):
        total = 0.0
        for _ in range(n):
            total += means[rng.randrange(n)]
        samples.append(100.0 * total / n)
    samples.sort()
    lo = samples[int(0.025 * draws)]
    hi = samples[min(draws - 1, int(0.975 * draws))]
    return {
        "clusters": n,
        "mean_pp": round(100.0 * sum(means) / n, 2),
        "ci95_pp": [round(lo, 2), round(hi, 2)],
    }


def summarize_arm(cases: list[dict], applied_field: str, top1_field: str, label: str) -> dict:
    total = len(cases)
    base_hits = sum(1 for c in cases if c["baseTop1"] == c["target"])
    re_hits = sum(1 for c in cases if c[top1_field] == c["target"])
    applied = sum(1 for c in cases if c[applied_field])
    rescued = sum(1 for c in cases if c["baseTop1"] != c["target"] and c[top1_field] == c["target"])
    regressed = sum(1 for c in cases if c["baseTop1"] == c["target"] and c[top1_field] != c["target"])
    changed_items = [
        {"reqId": c["reqId"], "context": c["context"], "from": c["baseTop1"], "to": c[top1_field],
         "target": c["target"], "outcome": "rescued" if c[top1_field] == c["target"] else ("regressed" if c["baseTop1"] == c["target"] else "neutral")}
        for c in cases if c[applied_field]
    ]
    return {
        "label": label,
        "total": total,
        "baseTop1": base_hits,
        "rerankTop1": re_hits,
        "deltaMicroPp": round(100.0 * (re_hits - base_hits) / total, 2),
        "applied": applied,
        "rescued": rescued,
        "regressed": regressed,
        "speakerCluster": cluster_bootstrap_pp(cases, "speakerId", applied_field, top1_field),
        "contextCluster": cluster_bootstrap_pp(cases, "context", applied_field, top1_field),
        "changedItems": changed_items,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default=None)
    parser.add_argument("--min2", type=Path, default=Path("build/candidate-rerank/aishell-1/conservative-dev-table-min2.json"))
    parser.add_argument("--min1", type=Path, default=Path("build/candidate-rerank/aishell-1/conservative-dev-table-min1.json"))
    parser.add_argument("--no-min1", action="store_true", help="Skip pushing the optional min1 comparison table")
    parser.add_argument("--requests", type=Path, default=Path("build/candidate-rerank/aishell-1/c1c-acceptance-requests-300.json"))
    parser.add_argument("--output-dir", type=Path, default=Path("build/candidate-rerank/a2-device"))
    args = parser.parse_args()

    args.output_dir.mkdir(parents=True, exist_ok=True)

    print("Pushing tables and acceptance requests to app cache...")
    push_to_cache(args.serial, args.min2, "a2-shadow-input/conservative-dev-table-min2.json")
    if not args.no_min1 and args.min1.is_file():
        push_to_cache(args.serial, args.min1, "a2-shadow-input/conservative-dev-table-min1.json")
    push_to_cache(args.serial, args.requests, "a2-shadow-input/c1c-acceptance-requests-300.json")

    try:
        print("Running ConservativePairShadowDeviceTest on device...")
        res = adb(
            args.serial,
            "shell",
            f"am instrument -w -r -e class {TEST_CLASS}#{TEST_METHOD} {TEST_PKG}/{TEST_RUNNER}",
            check=False,
        )
        (args.output_dir / "instrument.log").write_text(res.stdout + "\n" + res.stderr, encoding="utf-8")
        print(res.stdout)
        pulled = adb(
            args.serial,
            "shell",
            f"run-as {APP_PKG} cat cache/a2-shadow-device/report.json",
            check=False,
        )
        report = None
        if pulled.returncode == 0 and pulled.stdout.strip():
            report_path = args.output_dir / "report.json"
            report_path.write_text(pulled.stdout, encoding="utf-8")
            report = json.loads(pulled.stdout)
        if res.returncode != 0 or "OK (" not in res.stdout or "FAILURES" in res.stdout:
            if report is not None:
                mv = report.get("mappingVerification", {})
                mismatches = [d for d in mv.get("details", []) if d.get("status") == "mismatch"]
                p2_mismatches = [d for d in mv.get("page2Details", []) if d.get("status") == "mismatch"]
                print("MISMATCH DETAILS:", json.dumps(mismatches, ensure_ascii=False, indent=2), file=sys.stderr)
                print("PAGE2 MISMATCH DETAILS:", json.dumps(p2_mismatches, ensure_ascii=False, indent=2), file=sys.stderr)
            print("FAIL: instrumentation failed", file=sys.stderr)
            return 1
        if report is None:
            print("FAIL: report.json missing on device", file=sys.stderr)
            return 1
    finally:
        adb(
            args.serial,
            "shell",
            f"run-as {APP_PKG} rm -rf cache/a2-shadow-input cache/a2-shadow-device",
            check=False,
        )

    cases = report["cases"]
    bench = report["latencyBench"]
    base_wall_ms = [x / 1_000_000.0 for x in bench["baseWallNs"]]
    base_cpu_ms = [x / 1_000_000.0 for x in bench["baseCpuNs"]]
    shadow_wall_ms = [x / 1_000_000.0 for x in bench["shadowWallNs"]]
    shadow_cpu_ms = [x / 1_000_000.0 for x in bench["shadowCpuNs"]]
    overhead_wall_ms = [(s - b) / 1_000_000.0 for b, s in zip(bench["baseWallNs"], bench["shadowWallNs"])]
    overhead_cpu_ms = [(s - b) / 1_000_000.0 for b, s in zip(bench["baseCpuNs"], bench["shadowCpuNs"])]

    summary = {
        "device": report["device"],
        "config": report["config"],
        "requestsSha256": report["requestsSha256"],
        "localRequestsSha256": sha256_file(args.requests),
        "tableMin2Load": report["tableMin2"],
        "tableMin1Load": report.get("tableMin1"),
        "baseline": report["baseline"],
        "min2": summarize_arm(cases, "min2Applied", "min2Top1", "min_count=2"),
        "min1": summarize_arm(cases, "min1Applied", "min1Top1", "min_count=1") if report.get("tableMin1") else None,
        "mappingVerification": {
            k: v for k, v in report["mappingVerification"].items() if k not in ("details", "page2Details")
        },
        "privacyAndFallback": report["privacyAndFallback"],
        "latencyBenchSummary": {
            "samples": len(base_wall_ms),
            "rounds": bench["rounds"],
            "requestsPerRound": bench["requestsPerRound"],
            "baseWallMs": {"p50": percentile(base_wall_ms, 50), "p95": percentile(base_wall_ms, 95), "max": round(max(base_wall_ms), 4)},
            "baseCpuMs": {"p50": percentile(base_cpu_ms, 50), "p95": percentile(base_cpu_ms, 95), "max": round(max(base_cpu_ms), 4)},
            "shadowWallMs": {"p50": percentile(shadow_wall_ms, 50), "p95": percentile(shadow_wall_ms, 95), "max": round(max(shadow_wall_ms), 4)},
            "shadowCpuMs": {"p50": percentile(shadow_cpu_ms, 50), "p95": percentile(shadow_cpu_ms, 95), "max": round(max(shadow_cpu_ms), 4)},
            "pairedOverheadWallMs": {"p50": percentile(overhead_wall_ms, 50), "p95": percentile(overhead_wall_ms, 95), "max": round(max(overhead_wall_ms), 4)},
            "pairedOverheadCpuMs": {"p50": percentile(overhead_cpu_ms, 50), "p95": percentile(overhead_cpu_ms, 95), "max": round(max(overhead_cpu_ms), 4)},
        },
        "idleCheck": report["idleCheck"],
        "directEnergyMeasured": report["directEnergyMeasured"],
        "directEnergyNote": report["directEnergyNote"],
    }
    summary_path = args.output_dir / "summary.json"
    summary_path.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
