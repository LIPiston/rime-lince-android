#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Distill offline neural teacher scores + strictly train/dev empirical counts into compact LCP1 v1 binary.

Output is 100% wire-compatible with Android ConservativePairTable (LCP1 v1):
- Zero new Android runtime libraries or native .so dependencies.
- Zero extra GC or end-side power overhead.
- Strictly preserves same-length protection, privacy boundaries, and nativeIndex mapping.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import sys
import zlib
from collections import defaultdict
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
from export_lcp1 import decode_lcp1, encode_lcp1
from mine_distill_candidates import load_rime_dicts


def compute_dict_top1(py_to_words: Dict[str, List[Tuple[str, int]]]) -> Set[str]:
    is_top1: Set[str] = set()
    for _, wm in py_to_words.items():
        by_len: Dict[int, List[str]] = defaultdict(list)
        for w, _ in wm:
            by_len[len(w)].append(w)
        for ws in by_len.values():
            if ws:
                is_top1.add(ws[0])
    return is_top1


def rival_closure_prune(
    table: dict[str, dict[str, int]],
    is_dict_top1: Set[str],
    word_to_pys: Dict[str, List[str]],
) -> dict[str, dict[str, int]]:
    """Drop redundant dict-top1 entries that have no competing same-(pinyin, len) rival in the same context."""
    out: dict[str, dict[str, int]] = {}
    for ctx, cmap in table.items():
        py_len_words: Dict[Tuple[str, int], List[str]] = defaultdict(list)
        for w in cmap:
            for py in word_to_pys.get(w, ()):
                py_len_words[(py, len(w))].append(w)
        kept: dict[str, int] = {}
        for w, v in cmap.items():
            if w not in is_dict_top1:
                kept[w] = v
                continue
            if any(len(py_len_words[(py, len(w))]) >= 2 for py in word_to_pys.get(w, ())):
                kept[w] = v
        if kept:
            out[ctx] = kept
    return out


def build_rival_pruned_table(
    emp_counts_path: Path,
    observed_scores_path: Optional[Path],
    expanded_scores_path: Optional[Path],
    dict_paths: List[Path],
    alpha: float = 0.0,
    min_emp_keep: int = 2,
    emp1_gap: Optional[float] = 2.0,
    exp_margin_tau: Optional[float] = 4.5,
    exp_min_cond_ll: float = -9.0,
    exp_only_non_top1: bool = True,
) -> Tuple[dict[str, dict[str, int]], dict]:
    """Build the production conservative distilled LCP1 table with exact rival-closure pruning.

    Safety invariants:
    1. All empirical pairs with count >= min_emp_keep are retained (never overridden by teacher).
    2. Empirical count == 1 pairs are retained only when verified by the neural teacher
       (condLL gap from best homophone <= emp1_gap), filtering noisy typos/artifacts.
    3. Expanded zero-empirical neural winners are added only for (ctx, pinyin, len) keys
       never observed empirically, only at high margin/likelihood, and (by default) only
       for non-dict-top1 words.
    4. Exact rival-closure pruning drops redundant dict-top1 entries lacking any rival in ctx.
    """
    _, py_to_words, word_to_pys = load_rime_dicts(dict_paths)
    is_dict_top1 = compute_dict_top1(py_to_words)

    emp_doc = json.loads(emp_counts_path.read_text(encoding="utf-8"))
    emp_table: dict[str, dict[str, int]] = emp_doc["table"]
    out: dict[str, dict[str, int]] = defaultdict(dict)
    obs_keys: Set[Tuple[str, str, int]] = set()
    stats = {
        "mode": "rival_pruned",
        "alpha": alpha,
        "minEmpKeep": min_emp_keep,
        "emp1Gap": emp1_gap,
        "expMarginTau": exp_margin_tau,
        "expMinCondLL": exp_min_cond_ll,
        "expOnlyNonTop1": exp_only_non_top1,
        "empKept": 0,
        "emp1VerifiedAdded": 0,
        "expAdded": 0,
    }

    for ctx, cmap in emp_table.items():
        for w, c in cmap.items():
            ci = int(c)
            if ci >= min_emp_keep:
                out[ctx][w] = min(65535, ci)
                stats["empKept"] += 1

    if observed_scores_path and observed_scores_path.exists():
        with observed_scores_path.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                rec = json.loads(line)
                ctx = rec["context"]
                cands = rec["candidates"]
                obs_keys.add((ctx, rec["pinyin"], len(cands[0])))
                if emp1_gap is None:
                    continue
                emp_map = rec.get("empCounts", {})
                _, scores, best, _ = score_group(rec, alpha)
                best_score = scores[best]
                for w in cands:
                    if int(emp_map.get(w, 0)) == 1 and (best_score - scores[w]) <= emp1_gap:
                        if out[ctx].get(w, 0) < 2:
                            out[ctx][w] = 2
                            stats["emp1VerifiedAdded"] += 1

    if exp_margin_tau is not None and expanded_scores_path and expanded_scores_path.exists():
        with expanded_scores_path.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                rec = json.loads(line)
                ctx = rec["context"]
                cands = rec["candidates"]
                if (ctx, rec["pinyin"], len(cands[0])) in obs_keys:
                    continue
                _, _, best, margin = score_group(rec, alpha)
                if margin < exp_margin_tau:
                    continue
                if float(rec["condLL"][best]) < exp_min_cond_ll:
                    continue
                if exp_only_non_top1 and best in is_dict_top1:
                    continue
                if out[ctx].get(best, 0) < 2:
                    out[ctx][best] = 2
                    stats["expAdded"] += 1

    pre_pairs = sum(len(v) for v in out.values())
    final_table = rival_closure_prune(out, is_dict_top1, word_to_pys)
    stats["prePrunePairs"] = pre_pairs
    stats["prunedRedundantTop1"] = pre_pairs - sum(len(v) for v in final_table.values())
    stats["finalContexts"] = len(final_table)
    stats["finalPairs"] = sum(len(v) for v in final_table.values())
    return final_table, stats


def score_group(rec: dict, alpha: float) -> Tuple[List[str], Dict[str, float], str, float]:
    """Return (ranked_cands, scores, best_cand, margin_over_second)."""
    cands = rec["candidates"]
    cond = rec["condLL"]
    uni = rec["uniLL"]
    scores = {w: float(cond[w]) - alpha * float(uni[w]) for w in cands}
    ranked = sorted(cands, key=lambda w: (-scores[w], cands.index(w)))
    best = ranked[0]
    second = ranked[1] if len(ranked) > 1 else best
    margin = scores[best] - scores[second]
    return ranked, scores, best, margin


def build_distilled_table(
    emp_counts_path: Path,
    observed_scores_path: Optional[Path],
    expanded_scores_path: Optional[Path],
    mode: str,
    alpha: float,
    min_emp_keep: int,
    emp_keep_max_contradict: float,
    obs_margin_tau: float,
    obs_emp1_margin_tau: float,
    exp_margin_tau: float,
    exp_min_cond_ll: float,
    max_pairs_per_ctx: int,
    keep_emp_only: bool,
    score_mode: str = "hybrid",
) -> Tuple[dict[str, dict[str, int]], dict]:
    emp_doc = json.loads(emp_counts_path.read_text(encoding="utf-8"))
    emp_table: dict[str, dict[str, int]] = emp_doc["table"]

    # Track teacher-derived judgments per (ctx, w)
    out: dict[str, dict[str, int]] = defaultdict(dict)
    stats = {
        "mode": mode,
        "alpha": alpha,
        "minEmpKeep": min_emp_keep,
        "empKeepMaxContradict": emp_keep_max_contradict,
        "obsMarginTau": obs_margin_tau,
        "obsEmp1MarginTau": obs_emp1_margin_tau,
        "expMarginTau": exp_margin_tau,
        "expMinCondLL": exp_min_cond_ll,
        "maxPairsPerCtx": max_pairs_per_ctx,
        "keepEmpOnly": keep_emp_only,
        "empKept": 0,
        "empDroppedContradicted": 0,
        "obsAddedEmpGe2": 0,
        "obsAddedEmp1": 0,
        "obsAddedZeroEmp": 0,
        "expAdded": 0,
    }

    # Index observed teacher scores for contradiction filtering
    contradicted_pairs: set[Tuple[str, str]] = set()
    obs_teacher_pairs: List[Tuple[str, str, int, int]] = []  # (ctx, word, score, priority)

    if observed_scores_path and observed_scores_path.exists():
        with observed_scores_path.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                rec = json.loads(line)
                ctx = rec["context"]
                emp_map = rec.get("empCounts", {})
                ranked, scores, best, margin = score_group(rec, alpha)
                best_score = scores[best]
                # Mark strongly contradicted empirical pairs
                for w, sc in scores.items():
                    if emp_map.get(w, 0) > 0 and (best_score - sc) > emp_keep_max_contradict:
                        contradicted_pairs.add((ctx, w))

                if mode in ("obs_only", "obs_plus_exp", "distill_only", "hybrid_all"):
                    best_emp = int(emp_map.get(best, 0))
                    # Quantize teacher confidence to integer >= 2
                    # Margin 1.5 -> ~150, 3.0 -> ~300, etc., clamped to [2, 50000]
                    q_score = max(2, min(50000, int(round(margin * 100))))
                    if best_emp >= 2 and margin >= obs_margin_tau:
                        # Combine empirical strength + teacher margin
                        if score_mode == "teacher":
                            val = q_score
                        else:
                            val = max(2, min(60000, best_emp * 10 + q_score))
                        obs_teacher_pairs.append((ctx, best, val, 3))
                        stats["obsAddedEmpGe2"] += 1
                    elif best_emp == 1 and margin >= obs_emp1_margin_tau:
                        if score_mode == "teacher":
                            val = q_score
                        else:
                            val = max(2, min(60000, 10 + q_score))
                        obs_teacher_pairs.append((ctx, best, val, 2))
                        stats["obsAddedEmp1"] += 1
                    elif best_emp == 0 and margin >= exp_margin_tau:
                        # Teacher strongly prefers a homophone NOT even seen with this ctx!
                        if float(rec["condLL"][best]) >= exp_min_cond_ll:
                            obs_teacher_pairs.append((ctx, best, q_score, 1))
                            stats["obsAddedZeroEmp"] += 1

    # 1. Empirical counts (filtered against strong teacher contradictions)
    if keep_emp_only and mode != "distill_only":
        for ctx, cmap in emp_table.items():
            kept = sorted(
                ((w, int(c)) for w, c in cmap.items() if int(c) >= min_emp_keep),
                key=lambda kv: (-kv[1], kv[0]),
            )
            if max_pairs_per_ctx > 0:
                kept = kept[:max_pairs_per_ctx]
            for w, c in kept:
                if (ctx, w) in contradicted_pairs:
                    stats["empDroppedContradicted"] += 1
                    continue
                # Store empirical counts scaled by 10 when hybrid so teacher margins & emp counts align cleanly
                if score_mode == "hybrid" and mode != "emp_filtered":
                    out[ctx][w] = max(2, min(60000, c * 10))
                else:
                    out[ctx][w] = max(2, min(60000, c))
                stats["empKept"] += 1

    # 2. Merge teacher-distilled observed winners
    for ctx, w, val, _prio in obs_teacher_pairs:
        prev = out[ctx].get(w, 0)
        if val > prev:
            out[ctx][w] = val

    # 3. Merge expanded grid (top contexts x top confusable pinyins)
    if mode in ("exp_only", "obs_plus_exp", "distill_only", "hybrid_all") and expanded_scores_path and expanded_scores_path.exists():
        with expanded_scores_path.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                rec = json.loads(line)
                ctx = rec["context"]
                ranked, scores, best, margin = score_group(rec, alpha)
                if margin < exp_margin_tau:
                    continue
                if float(rec["condLL"][best]) < exp_min_cond_ll:
                    continue
                q_score = max(2, min(50000, int(round(margin * 100))))
                prev = out[ctx].get(best, 0)
                if q_score > prev:
                    out[ctx][best] = q_score
                    stats["expAdded"] += 1

    # Clean empty contexts and enforce optional final per-context cap (0 = unlimited)
    final_table: dict[str, dict[str, int]] = {}
    for ctx, cmap in out.items():
        items = [(w, int(v)) for w, v in cmap.items() if int(v) >= 2]
        if not items:
            continue
        if max_pairs_per_ctx > 0 and len(items) > max_pairs_per_ctx:
            items.sort(key=lambda kv: (-kv[1], kv[0]))
            items = items[:max_pairs_per_ctx]
        final_table[ctx] = dict(items)

    stats["finalContexts"] = len(final_table)
    stats["finalPairs"] = sum(len(v) for v in final_table.values())
    return final_table, stats


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--emp-counts", type=Path, required=True)
    parser.add_argument("--observed-scores", type=Path, default=None)
    parser.add_argument("--expanded-scores", type=Path, default=None)
    parser.add_argument(
        "--mode",
        choices=("emp_filtered", "obs_only", "exp_only", "obs_plus_exp", "distill_only", "hybrid_all", "rival_pruned"),
        default="hybrid_all",
    )
    parser.add_argument("--dict", dest="dicts", action="append", type=Path, default=None)
    parser.add_argument("--emp1-gap", type=float, default=2.0)
    parser.add_argument("--exp-allow-top1", action="store_true")
    parser.add_argument("--alpha", type=float, default=0.0)
    parser.add_argument("--min-emp-keep", type=int, default=2)
    parser.add_argument("--emp-keep-max-contradict", type=float, default=3.0)
    parser.add_argument("--obs-margin-tau", type=float, default=1.0)
    parser.add_argument("--obs-emp1-margin-tau", type=float, default=1.5)
    parser.add_argument("--exp-margin-tau", type=float, default=2.5)
    parser.add_argument("--exp-min-cond-ll", type=float, default=-12.0)
    parser.add_argument("--max-pairs-per-ctx", type=int, default=0, help="0 = unlimited")
    parser.add_argument("--no-emp-only", action="store_true")
    parser.add_argument("--score-mode", choices=("hybrid", "teacher"), default="hybrid")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    if args.mode == "rival_pruned":
        if not args.dicts:
            parser.error("--dict is required for --mode rival_pruned")
        table, stats = build_rival_pruned_table(
            emp_counts_path=args.emp_counts,
            observed_scores_path=args.observed_scores,
            expanded_scores_path=args.expanded_scores,
            dict_paths=args.dicts,
            alpha=args.alpha,
            min_emp_keep=args.min_emp_keep,
            emp1_gap=args.emp1_gap if args.emp1_gap >= 0 else None,
            exp_margin_tau=args.exp_margin_tau if args.exp_margin_tau >= 0 else None,
            exp_min_cond_ll=args.exp_min_cond_ll,
            exp_only_non_top1=not args.exp_allow_top1,
        )
    else:
        table, stats = build_distilled_table(
            emp_counts_path=args.emp_counts,
            observed_scores_path=args.observed_scores,
            expanded_scores_path=args.expanded_scores,
            mode=args.mode,
            alpha=args.alpha,
            min_emp_keep=args.min_emp_keep,
            emp_keep_max_contradict=args.emp_keep_max_contradict,
            obs_margin_tau=args.obs_margin_tau,
            obs_emp1_margin_tau=args.obs_emp1_margin_tau,
            exp_margin_tau=args.exp_margin_tau,
            exp_min_cond_ll=args.exp_min_cond_ll,
            max_pairs_per_ctx=args.max_pairs_per_ctx,
            keep_emp_only=not args.no_emp_only,
            score_mode=args.score_mode,
        )
    encoded = encode_lcp1(table, min_count=2)
    # Round-trip check
    dec_min, dec_table = decode_lcp1(encoded)
    assert dec_min == 2 and len(dec_table) == len(table), "LCP1 round-trip mismatch"

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(encoded)
    stats["output"] = str(args.output)
    stats["rawBytes"] = len(encoded)
    stats["gzipBytes"] = len(zlib.compress(encoded, level=9))
    stats["sha256"] = hashlib.sha256(encoded).hexdigest()
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
