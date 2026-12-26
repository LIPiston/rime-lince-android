#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Offline evaluator simulating Android ConservativePairReranker.computeTopKPermutation on real GM1901 Top-5 captures."""
from __future__ import annotations

import argparse
import hashlib
import json
import random
import re
import sys
import zlib
from pathlib import Path
from typing import Dict, List, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from export_lcp1 import decode_lcp1

CJK_ONLY_RE = re.compile(r"[^\u4e00-\u9fff]")


def is_valid_context(ctx: str | None) -> bool:
    return bool(ctx) and 1 <= len(ctx) <= 16 and not CJK_ONLY_RE.search(ctx)


def rerank_top5(ctx: str | None, top5: List[dict], table: Dict[str, Dict[str, int]], min_count: int) -> Tuple[str, bool, str]:
    if not top5:
        return "", False, "empty"
    if not is_valid_context(ctx) or len(top5) < 2:
        return top5[0]["text"], False, "invalid-ctx-or-few"
    cmap = table.get(ctx)  # type: ignore[arg-type]
    if not cmap:
        return top5[0]["text"], False, "unknown-ctx"
    top1_len = len(top5[0]["text"])
    scores = [int(cmap.get(c["text"], 0)) if len(c["text"]) == top1_len else 0 for c in top5]
    best = max(scores)
    if best < min_count or best <= scores[0]:
        return top5[0]["text"], False, "no-strict-evidence"
    order = sorted(range(len(top5)), key=lambda i: (-scores[i], i))
    return top5[order[0]]["text"], True, "strict-evidence"


def cluster_ci(cases: List[dict], preds: List[str], key: str = "speakerId", seed: int = 20261226, draws: int = 5000):
    clusters: Dict[str, List[float]] = {}
    for c, p in zip(cases, preds):
        b = 1.0 if c["baseTop1"] == c["target"] else 0.0
        r = 1.0 if p == c["target"] else 0.0
        clusters.setdefault(c[key], []).append(r - b)
    means = [sum(v) / len(v) for v in clusters.values()]
    n = len(means)
    if n < 30:
        return None
    rng = random.Random(seed)
    samples = sorted(100.0 * sum(means[rng.randrange(n)] for _ in range(n)) / n for _ in range(draws))
    return [round(samples[int(0.025 * draws)], 2), round(samples[int(0.975 * draws)], 2)]


def eval_table_on_reports(table_path: Path, reports: Dict[str, Path], baseline_table_path: Path | None = None) -> dict:
    raw = table_path.read_bytes()
    min_count, table = decode_lcp1(raw)
    deflated_bytes = len(zlib.compress(raw, level=9))

    base_table = None
    base_min_count = None
    if baseline_table_path and baseline_table_path.exists():
        base_min_count, base_table = decode_lcp1(baseline_table_path.read_bytes())

    out = {
        "table": str(table_path),
        "rawBytes": len(raw),
        "deflatedBytes": deflated_bytes,
        "sha256": hashlib.sha256(raw).hexdigest(),
        "minCount": min_count,
        "contextCount": len(table),
        "pairCount": sum(len(v) for v in table.values()),
        "datasets": {},
    }

    total_base = total_new = total_rescued = total_regressed = total_n = 0
    total_vs_a2_gain = total_vs_a2_loss = 0

    for name, rp in reports.items():
        d = json.loads(rp.read_text(encoding="utf-8"))
        cases = d["cases"]
        base_ok = new_ok = rescued = regressed = applied = 0
        vs_a2_gain = vs_a2_loss = 0
        preds = []
        reg_examples = []
        gain_vs_a2_examples = []
        loss_vs_a2_examples = []

        for c in cases:
            top5 = c["baseTop5"]
            b_ok = c["baseTop1"] == c["target"]
            pred, app, _ = rerank_top5(c["context"], top5, table, min_count)
            preds.append(pred)
            n_ok = pred == c["target"]
            if b_ok:
                base_ok += 1
            if n_ok:
                new_ok += 1
            if app:
                applied += 1
            if n_ok and not b_ok:
                rescued += 1
            if not n_ok and b_ok:
                regressed += 1
                reg_examples.append((c["reqId"], c["context"], c["rawInput"], c["baseTop1"], pred, c["target"]))

            if base_table is not None:
                a2_pred, _, _ = rerank_top5(c["context"], top5, base_table, base_min_count)  # type: ignore[arg-type]
                a2_ok = a2_pred == c["target"]
                if n_ok and not a2_ok:
                    vs_a2_gain += 1
                    gain_vs_a2_examples.append((c["reqId"], c["context"], c["rawInput"], a2_pred, pred, c["target"]))
                elif not n_ok and a2_ok:
                    vs_a2_loss += 1
                    loss_vs_a2_examples.append((c["reqId"], c["context"], c["rawInput"], a2_pred, pred, c["target"]))

        n = len(cases)
        total_base += base_ok
        total_new += new_ok
        total_rescued += rescued
        total_regressed += regressed
        total_n += n
        total_vs_a2_gain += vs_a2_gain
        total_vs_a2_loss += vs_a2_loss

        out["datasets"][name] = {
            "n": n,
            "baseTop1": base_ok,
            "newTop1": new_ok,
            "acc": round(100.0 * new_ok / n, 2),
            "applied": applied,
            "rescued": rescued,
            "regressed": regressed,
            "netDelta": rescued - regressed,
            "speakerCI95pp": cluster_ci(cases, preds, "speakerId"),
            "vsA2Gain": vs_a2_gain,
            "vsA2Loss": vs_a2_loss,
            "regressions": reg_examples[:15],
            "gainsVsA2": gain_vs_a2_examples[:20],
            "lossesVsA2": loss_vs_a2_examples[:15],
        }

    out["totals"] = {
        "n": total_n,
        "baseTop1": total_base,
        "newTop1": total_new,
        "acc": round(100.0 * total_new / total_n, 2),
        "rescued": total_rescued,
        "regressed": total_regressed,
        "netDelta": total_rescued - total_regressed,
        "vsA2Gain": total_vs_a2_gain,
        "vsA2Loss": total_vs_a2_loss,
        "vsA2Net": total_vs_a2_gain - total_vs_a2_loss,
    }
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tables", nargs="+", type=Path)
    parser.add_argument("--baseline-lcp1", type=Path, default=Path("app/src/main/assets/candidate-rerank/lince-context-pairs.bin"))
    parser.add_argument("--aishell", type=Path, default=Path("build/candidate-rerank/a2-multidomain-aishell/report.json"))
    parser.add_argument("--colloquial-test", type=Path, default=Path("build/candidate-rerank/a2-multidomain-colloquial/report.json"))
    parser.add_argument("--colloquial-val", type=Path, default=Path("build/candidate-rerank/a2-val-length-guard/report.json"))
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    reports = {
        "aishell": args.aishell,
        "colloquial_test": args.colloquial_test,
        "colloquial_val": args.colloquial_val,
    }
    for tp in args.tables:
        res = eval_table_on_reports(tp, reports, args.baseline_lcp1)
        t = res["totals"]
        print(
            f"\n[{tp.name}] raw={res['rawBytes']:,}B gz={res['deflatedBytes']:,}B "
            f"ctx={res['contextCount']:,} pairs={res['pairCount']:,} min={res['minCount']}"
        )
        print(
            f"  TOTAL: {t['baseTop1']} -> {t['newTop1']}/{t['n']} ({t['acc']}%) "
            f"+{t['rescued']}/-{t['regressed']} (net {t['netDelta']:+d}) | vs A2: +{t['vsA2Gain']}/-{t['vsA2Loss']} (net {t['vsA2Net']:+d})"
        )
        for dname, ds in res["datasets"].items():
            print(
                f"    {dname:16s}: {ds['baseTop1']} -> {ds['newTop1']}/{ds['n']} ({ds['acc']}%) "
                f"+{ds['rescued']}/-{ds['regressed']} vsA2:+{ds['vsA2Gain']}/-{ds['vsA2Loss']} CI={ds['speakerCI95pp']}"
            )
            if args.verbose and ds["regressions"]:
                print(f"      regs: {ds['regressions']}")
            if args.verbose and ds["lossesVsA2"]:
                print(f"      lossVsA2: {ds['lossesVsA2']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
