#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Root-assisted interleaved OFF vs ON direct power & performance benchmark on GM1901.

Requires:
  - Device discharging (AC=false, USB=false) for clean BMS fuel-gauge readings
  - Root `su` access to read /sys/class/power_supply/bms/{charge_counter,current_now,voltage_now}
  - Never modifies system settings, partitions, or personal app data.
"""
from __future__ import annotations

import argparse
import json
import math
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

APP_PKG = "io.github.lipiston.rimelince.debug"
TEST_PKG = f"{APP_PKG}.test"
TEST_RUNNER = "androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS = "org.fcitx.fcitx5.android.core.ContextPairRerankDeviceTest"
TEST_METHOD = "runRootPowerPerfWorkload"


def adb(serial: str | None, *args: str, check: bool = True) -> subprocess.CompletedProcess:
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(args)
    return subprocess.run(cmd, check=check, text=True, capture_output=True)


def su(serial: str | None, shell_cmd: str, check: bool = True) -> str:
    return adb(serial, "shell", f"su -c '{shell_cmd}'", check=check).stdout


def read_bms(serial: str | None) -> dict | None:
    raw = su(
        serial,
        "cat /proc/uptime /sys/class/power_supply/bms/charge_counter "
        "/sys/class/power_supply/bms/current_now /sys/class/power_supply/bms/voltage_now "
        "/sys/class/power_supply/battery/temp /sys/class/power_supply/battery/status 2>/dev/null",
        check=False,
    ).splitlines()
    if len(raw) < 6:
        return None
    try:
        up = float(raw[0].split()[0])
        cc_uah = int(raw[1].strip())
        i_ua = int(raw[2].strip())
        v_uv = int(raw[3].strip())
        temp_dc = int(raw[4].strip())
        status = raw[5].strip()
        return {
            "uptime_s": up,
            "cc_uah": cc_uah,
            "i_ua": i_ua,
            "v_uv": v_uv,
            "power_mw": (i_ua * v_uv) / 1e9,
            "temp_c": temp_dc / 10.0,
            "status": status,
        }
    except ValueError:
        return None


def percentile(values: list[float], p: int) -> float:
    s = sorted(values)
    idx = max(0, min(len(s) - 1, (len(s) * p + 99) // 100 - 1))
    return round(s[idx], 4)


def run_single(
    serial: str | None,
    mode: str,
    loops: int,
    idle_seconds: int,
    pace_ms: int,
    tag: str,
) -> dict:
    # Clear marker & stale output before start
    adb(serial, "shell", f"run-as {APP_PKG} rm -f cache/a2-power-phase cache/a2-power-perf-{mode}.json", check=False)
    adb(serial, "logcat", "-c", check=False)

    samples: list[dict] = []
    stop_flag = threading.Event()
    phase_state = {"active": False, "start_uptime": None, "end_uptime": None}
    phase_start_marker = "IDLE_START" if idle_seconds > 0 else "WORKLOAD_START"
    phase_end_marker = "IDLE_END" if idle_seconds > 0 else "WORKLOAD_END"

    def sampler():
        while not stop_flag.is_set():
            s = read_bms(serial)
            if s is not None:
                marker = adb(
                    serial, "shell",
                    f"run-as {APP_PKG} cat cache/a2-power-phase 2>/dev/null",
                    check=False,
                ).stdout.strip()
                in_active = marker.startswith(phase_start_marker)
                if in_active and phase_state["start_uptime"] is None:
                    phase_state["start_uptime"] = s["uptime_s"]
                    phase_state["active"] = True
                elif marker.startswith(phase_end_marker) and phase_state["active"]:
                    phase_state["end_uptime"] = s["uptime_s"]
                    phase_state["active"] = False
                s["phase"] = marker.split()[0] if marker else "PREP"
                samples.append(s)
            time.sleep(0.2)

    th = threading.Thread(target=sampler, daemon=True)
    th.start()

    try:
        res = adb(
            serial,
            "shell",
            f"am instrument -w -r "
            f"-e class {TEST_CLASS}#{TEST_METHOD} "
            f"-e mode {mode} -e loops {loops} -e idleSeconds {idle_seconds} -e paceMs {pace_ms} "
            f"{TEST_PKG}/{TEST_RUNNER}",
            check=False,
        )
    finally:
        stop_flag.set()
        th.join(timeout=5.0)

    if res.returncode != 0 or "OK (" not in res.stdout:
        raise RuntimeError(f"Run {tag} failed:\n{res.stdout}\n{res.stderr}")

    raw_json = adb(serial, "shell", f"run-as {APP_PKG} cat cache/a2-power-perf-{mode}.json").stdout
    metrics = json.loads(raw_json)
    adb(serial, "shell", f"run-as {APP_PKG} rm -f cache/a2-power-phase cache/a2-power-perf-{mode}.json", check=False)

    # Filter samples strictly to active workload / idle window
    active = [s for s in samples if s["phase"] == phase_start_marker]
    if len(active) >= 2:
        dt_s = active[-1]["uptime_s"] - active[0]["uptime_s"]
        # Trapezoidal integration of instantaneous BMS power P(t) = V(t)*I(t)
        energy_mj = 0.0
        for a, b in zip(active, active[1:]):
            energy_mj += 0.5 * (a["power_mw"] + b["power_mw"]) * (b["uptime_s"] - a["uptime_s"])
        mean_power_mw = energy_mj / dt_s if dt_s > 0 else 0.0
        mean_v = statistics.mean(s["v_uv"] / 1e6 for s in active)
        delta_cc_uah = active[0]["cc_uah"] - active[-1]["cc_uah"]
        # uAh * V = uWh = 3.6 mJ
        coulomb_energy_mj = delta_cc_uah * mean_v * 3.6
        start_temp = active[0]["temp_c"]
        end_temp = active[-1]["temp_c"]
    else:
        dt_s = energy_mj = mean_power_mw = coulomb_energy_mj = start_temp = end_temp = 0.0
        delta_cc_uah = 0

    comp_ms = [x / 1e6 for x in metrics.pop("compWallNs", [])]
    key_ms = [x / 1e6 for x in metrics.pop("keyWallNs", [])]

    return {
        "tag": tag,
        "mode": mode,
        "idleSeconds": idle_seconds,
        "metrics": metrics,
        "compLatencyMs": {
            "count": len(comp_ms),
            "p50": percentile(comp_ms, 50) if comp_ms else None,
            "p95": percentile(comp_ms, 95) if comp_ms else None,
            "p99": percentile(comp_ms, 99) if comp_ms else None,
            "max": round(max(comp_ms), 4) if comp_ms else None,
        },
        "keyLatencyMs": {
            "count": len(key_ms),
            "p50": percentile(key_ms, 50) if key_ms else None,
            "p95": percentile(key_ms, 95) if key_ms else None,
            "p99": percentile(key_ms, 99) if key_ms else None,
            "max": round(max(key_ms), 4) if key_ms else None,
        },
        "bmsPower": {
            "activeSamples": len(active),
            "windowSec": round(dt_s, 3),
            "meanPowerMw": round(mean_power_mw, 2),
            "integratedEnergyMj": round(energy_mj, 2),
            "deltaChargeUah": delta_cc_uah,
            "coulombEnergyMj": round(coulomb_energy_mj, 2),
            "startTempC": start_temp,
            "endTempC": end_temp,
        },
        "rawActiveSamples": active,
    }


def mean_sd(vals: list[float]) -> dict:
    if not vals:
        return {"mean": None, "sd": None}
    return {
        "mean": round(statistics.mean(vals), 3),
        "sd": round(statistics.stdev(vals), 3) if len(vals) > 1 else 0.0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default=None)
    parser.add_argument("--loops", type=int, default=20)
    parser.add_argument("--pace-ms", type=int, default=10)
    parser.add_argument("--idle-seconds", type=int, default=15)
    parser.add_argument("--cooldown-seconds", type=int, default=5)
    parser.add_argument("--output-dir", type=Path, default=Path("build/candidate-rerank/root-power-perf"))
    args = parser.parse_args()

    args.output_dir.mkdir(parents=True, exist_ok=True)
    probe = read_bms(args.serial)
    if not probe or probe["status"] != "Discharging":
        print(f"WARN: unexpected battery state: {probe}", file=sys.stderr)

    # Interleaved AB, BA, AB order cancels thermal/battery voltage drift
    schedule = [
        ("active", "off", "off_1"),
        ("active", "on", "on_1"),
        ("active", "on", "on_2"),
        ("active", "off", "off_2"),
        ("active", "off", "off_3"),
        ("active", "on", "on_3"),
        ("idle", "off", "idle_off"),
        ("idle", "on", "idle_on"),
    ]

    runs = []
    for kind, mode, tag in schedule:
        print(f"=== Running {tag} ({kind}, mode={mode}) ===", flush=True)
        r = run_single(
            args.serial,
            mode=mode,
            loops=args.loops if kind == "active" else 1,
            idle_seconds=args.idle_seconds if kind == "idle" else 0,
            pace_ms=args.pace_ms,
            tag=tag,
        )
        runs.append(r)
        print(
            f"  wall={r['metrics']['wallMs']:.1f}ms cpu={r['metrics']['processCpuMs']}ms "
            f"pss={r['metrics']['pssAfterKb']}KB rescued={r['metrics']['rescuedCommits']} "
            f"power={r['bmsPower']['meanPowerMw']}mW energy={r['bmsPower']['integratedEnergyMj']}mJ "
            f"coulomb={r['bmsPower']['coulombEnergyMj']}mJ dCC={r['bmsPower']['deltaChargeUah']}uAh "
            f"temp={r['bmsPower']['startTempC']}->{r['bmsPower']['endTempC']}C "
            f"samples={r['bmsPower']['activeSamples']}",
            flush=True,
        )
        time.sleep(args.cooldown_seconds)

    def agg(mode: str, idle: bool) -> dict:
        sel = [r for r in runs if r["mode"] == mode and (r["idleSeconds"] > 0) == idle]
        return {
            "runs": [r["tag"] for r in sel],
            "wallMs": mean_sd([r["metrics"]["wallMs"] for r in sel]),
            "processCpuMs": mean_sd([r["metrics"]["processCpuMs"] for r in sel]),
            "pssAfterKb": mean_sd([r["metrics"]["pssAfterKb"] for r in sel]),
            "javaHeapAfterMb": mean_sd([r["metrics"]["javaHeapAfterBytes"] / 1048576.0 for r in sel]),
            "gcCountDelta": mean_sd([r["metrics"]["gcCountDelta"] for r in sel]),
            "gcTimeMsDelta": mean_sd([r["metrics"]["gcTimeMsDelta"] for r in sel]),
            "keyP50Ms": mean_sd([r["keyLatencyMs"]["p50"] for r in sel if r["keyLatencyMs"]["p50"] is not None]),
            "keyP95Ms": mean_sd([r["keyLatencyMs"]["p95"] for r in sel if r["keyLatencyMs"]["p95"] is not None]),
            "compP50Ms": mean_sd([r["compLatencyMs"]["p50"] for r in sel if r["compLatencyMs"]["p50"] is not None]),
            "compP95Ms": mean_sd([r["compLatencyMs"]["p95"] for r in sel if r["compLatencyMs"]["p95"] is not None]),
            "meanPowerMw": mean_sd([r["bmsPower"]["meanPowerMw"] for r in sel]),
            "integratedEnergyMj": mean_sd([r["bmsPower"]["integratedEnergyMj"] for r in sel]),
            "coulombEnergyMj": mean_sd([r["bmsPower"]["coulombEnergyMj"] for r in sel]),
            "energyPerCompMj": mean_sd([
                r["bmsPower"]["integratedEnergyMj"] / r["metrics"]["totalCompositions"]
                for r in sel if r["metrics"]["totalCompositions"] > 0
            ]),
            "rescuedCommits": [r["metrics"]["rescuedCommits"] for r in sel],
        }

    summary = {
        "device": "GM1901 (OnePlus 7, Android 16/API 36, root BMS fuel gauge)",
        "sensorSource": "/sys/class/power_supply/bms/{charge_counter,current_now,voltage_now}",
        "initialBattery": probe,
        "loops": args.loops,
        "paceMs": args.pace_ms,
        "idleSeconds": args.idle_seconds,
        "activeOff": agg("off", False),
        "activeOn": agg("on", False),
        "idleOff": agg("off", True),
        "idleOn": agg("on", True),
    }
    # Strip huge raw arrays from summary; keep full raw in runs.json
    (args.output_dir / "runs.json").write_text(json.dumps(runs, ensure_ascii=False, indent=2), encoding="utf-8")
    (args.output_dir / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("\n=== SUMMARY ===")
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
