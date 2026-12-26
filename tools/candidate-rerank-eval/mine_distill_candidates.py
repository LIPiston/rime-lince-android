#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Mine zero-leakage (context, homophone-group) candidates for offline neural teacher distillation.

Strictly uses ONLY training/development splits (never acceptance/test/val splits):
- AISHELL-1 dev split: sha256(source_group)[:8] % 100 >= 20
- KdConv train splits: film_train.json, music_train.json, travel_train.json
- CrossWOZ train split: crosswoz_train.json.zip -> train.json
- Read-only Rime dictionary: rime/rime-lince/cn_dicts/{base,ext}.dict.yaml

Also carves out an internal deterministic train-tune split (10% of train source groups)
so teacher scoring templates, PMI alpha, and margin thresholds can be tuned without
touching any external benchmark or acceptance set.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
import zipfile
from collections import Counter, defaultdict
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

CJK_CHAR_RE = re.compile(r"[^\u4e00-\u9fff]")
CJK_CLAUSE_RE = re.compile(r"[\u4e00-\u9fff]+")


def is_internal_tune(source_group: str) -> bool:
    """Deterministic ~5% tune slice strictly inside the training pool."""
    return int(hashlib.sha256(f"neural-tune:{source_group}".encode("utf-8")).hexdigest()[:8], 16) % 100 < 5


def is_aishell_dev(source_group: str) -> bool:
    """Exact same dev/acceptance split rule as conservative_pair_rerank.py."""
    return int(hashlib.sha256(source_group.encode("utf-8")).hexdigest()[:8], 16) % 100 >= 20


def load_rime_dicts(dict_paths: Sequence[Path]) -> Tuple[set[str], Dict[str, List[Tuple[str, int]]], Dict[str, List[str]]]:
    """Return (word_set, pinyin_to_weighted_words, word_to_pinyins)."""
    word_set: set[str] = set()
    pinyin_map: Dict[str, Dict[str, int]] = defaultdict(dict)
    word_pinyins: Dict[str, set[str]] = defaultdict(set)

    for dp in dict_paths:
        in_body = False
        with dp.open("r", encoding="utf-8") as f:
            for line in f:
                line = line.rstrip("\n")
                if not in_body:
                    if line == "...":
                        in_body = True
                    continue
                if not line or line.startswith("#"):
                    continue
                parts = line.split("\t")
                if len(parts) < 2:
                    continue
                word = parts[0].strip()
                if not word or CJK_CHAR_RE.search(word):
                    continue
                pinyin = " ".join(parts[1].strip().split())
                if not pinyin:
                    continue
                weight = 1
                if len(parts) >= 3:
                    w_str = parts[2].strip()
                    if w_str.isdigit():
                        weight = int(w_str)
                if len(word) <= 4:
                    word_set.add(word)
                if 2 <= len(word) <= 4:
                    prev = pinyin_map[pinyin].get(word, -1)
                    if weight > prev:
                        pinyin_map[pinyin][word] = weight
                    word_pinyins[word].add(pinyin)

    pinyin_to_words: Dict[str, List[Tuple[str, int]]] = {}
    for py, wm in pinyin_map.items():
        pinyin_to_words[py] = sorted(wm.items(), key=lambda kv: (-kv[1], kv[0]))
    word_to_pinyins = {w: sorted(pys) for w, pys in word_pinyins.items()}
    return word_set, pinyin_to_words, word_to_pinyins


def segment_clause(text: str, word_set: set[str]) -> List[str]:
    """Forward max-match segmentation matching conservative_pair_rerank.py."""
    out: List[str] = []
    i, n = 0, len(text)
    while i < n:
        m = next((text[i : i + L] for L in (4, 3, 2) if i + L <= n and text[i : i + L] in word_set), None)
        if m:
            out.append(m)
            i += len(m)
        else:
            out.append(text[i])
            i += 1
    return out


def iter_aishell_dev_clauses(intake_tsv: Path) -> List[Tuple[str, str]]:
    out: List[Tuple[str, str]] = []
    with intake_tsv.open("r", encoding="utf-8") as f:
        for r in csv.DictReader(f, delimiter="\t"):
            spk = (r.get("source_group") or "").strip()
            text = (r.get("text") or "").strip()
            if not spk or not text or CJK_CHAR_RE.search(text):
                continue
            if not is_aishell_dev(spk):
                continue  # strictly exclude acceptance speakers
            out.append((f"aishell_dev:{spk}", text))
    return out


def iter_kdconv_train_clauses(kdconv_paths: Sequence[Path]) -> List[Tuple[str, str]]:
    out: List[Tuple[str, str]] = []
    for kp in kdconv_paths:
        domain = kp.stem
        data = json.loads(kp.read_text(encoding="utf-8"))
        for idx, conv in enumerate(data):
            group = f"kdconv_{domain}:{idx}"
            for msg in conv.get("messages", []):
                text = (msg.get("message") or "").strip()
                if not text:
                    continue
                for clause in CJK_CLAUSE_RE.findall(text):
                    if len(clause) >= 2:
                        out.append((group, clause))
    return out


def iter_crosswoz_train_clauses(crosswoz_zip: Path) -> List[Tuple[str, str]]:
    out: List[Tuple[str, str]] = []
    with zipfile.ZipFile(crosswoz_zip) as zf:
        inner = zf.namelist()[0]
        data = json.loads(zf.read(inner).decode("utf-8"))
    for cid, conv in data.items():
        group = f"crosswoz_train:{cid}"
        for msg in conv.get("messages", []):
            text = (msg.get("content") or "").strip()
            if not text:
                continue
            for clause in CJK_CLAUSE_RE.findall(text):
                if len(clause) >= 2:
                    out.append((group, clause))
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--aishell-intake", type=Path, required=True)
    parser.add_argument("--kdconv-train", dest="kdconv_trains", action="append", type=Path, required=True)
    parser.add_argument("--crosswoz-train-zip", type=Path, required=True)
    parser.add_argument("--dict", dest="dicts", action="append", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--max-homophones", type=int, default=5)
    parser.add_argument("--max-mine-contexts", type=int, default=2500)
    parser.add_argument("--max-homophone-groups-per-ctx", type=int, default=400)
    parser.add_argument("--top-confusable-pinyins", type=int, default=1200)
    args = parser.parse_args()

    print("Loading Rime dictionaries...", flush=True)
    word_set, pinyin_to_words, word_to_pinyins = load_rime_dicts(args.dicts)
    print(f"  word_set={len(word_set)}, pinyins={len(pinyin_to_words)}, words={len(word_to_pinyins)}", flush=True)

    print("Loading strictly train/dev clauses (zero acceptance/test/val leakage)...", flush=True)
    aishell_clauses = iter_aishell_dev_clauses(args.aishell_intake)
    kdconv_clauses = iter_kdconv_train_clauses(args.kdconv_trains)
    crosswoz_clauses = iter_crosswoz_train_clauses(args.crosswoz_train_zip)
    print(
        f"  aishell_dev={len(aishell_clauses)}, kdconv_train={len(kdconv_clauses)}, crosswoz_train={len(crosswoz_clauses)}",
        flush=True,
    )

    all_clauses = aishell_clauses + kdconv_clauses + crosswoz_clauses
    fit_counts: Dict[str, Counter] = defaultdict(Counter)
    ctx_freq: Counter = Counter()
    word_freq: Counter = Counter()
    domain_fit_counts: Dict[str, Dict[str, Counter]] = {
        "aishell": defaultdict(Counter),
        "dialogue": defaultdict(Counter),
    }

    tune_examples: List[dict] = []
    seen_tune_keys = set()
    fit_clauses = 0
    tune_clauses = 0

    for group, clause in all_clauses:
        toks = segment_clause(clause, word_set)
        is_tune = is_internal_tune(group)
        if is_tune:
            tune_clauses += 1
        else:
            fit_clauses += 1
        dom = "aishell" if group.startswith("aishell_dev:") else "dialogue"

        for i in range(1, len(toks)):
            ctx, w = toks[i - 1], toks[i]
            if not (2 <= len(ctx) <= 4 and 2 <= len(w) <= 3):
                continue
            if is_tune:
                pys = word_to_pinyins.get(w)
                if not pys:
                    continue
                py = pys[0]
                cands = [cw for cw, _ in pinyin_to_words.get(py, []) if len(cw) == len(w)][: args.max_homophones]
                if len(cands) < 2 or w not in cands:
                    continue
                key = (ctx, py, w)
                if key not in seen_tune_keys:
                    seen_tune_keys.add(key)
                    tune_examples.append({
                        "group": group,
                        "domain": dom,
                        "context": ctx,
                        "pinyin": py,
                        "target": w,
                        "candidates": cands,
                    })
            else:
                fit_counts[ctx][w] += 1
                domain_fit_counts[dom][ctx][w] += 1
                ctx_freq[ctx] += 1
                word_freq[w] += 1

    # Cap tune examples deterministically (balanced by domain)
    aishell_tune = [x for x in tune_examples if x["domain"] == "aishell"]
    dialogue_tune = [x for x in tune_examples if x["domain"] == "dialogue"]
    aishell_tune.sort(key=lambda x: hashlib.sha256(f"{x['context']}|{x['pinyin']}|{x['target']}".encode()).hexdigest())
    dialogue_tune.sort(key=lambda x: hashlib.sha256(f"{x['context']}|{x['pinyin']}|{x['target']}".encode()).hexdigest())
    tune_eval = aishell_tune[:1500] + dialogue_tune[:1500]

    print(
        f"  fit_clauses={fit_clauses}, tune_clauses={tune_clauses}, contexts={len(fit_counts)}, "
        f"total_pairs={sum(len(v) for v in fit_counts.values())}, tune_eval={len(tune_eval)}",
        flush=True,
    )

    # 1. Empirical observed pairs (both count >= 2 and count == 1!) with homophone competition groups
    emp_groups: List[dict] = []
    seen_group_keys = set()
    # Keep track of count >= 2 pairs for baseline comparison & verification
    full_emp_counts: Dict[str, Dict[str, int]] = {}
    for ctx, cmap in fit_counts.items():
        full_emp_counts[ctx] = dict(cmap)

    # Also build observed (ctx, py) -> dict[w, count]
    ctx_py_seen = 0
    for ctx, cmap in sorted(fit_counts.items()):
        for w, cnt in cmap.most_common(48):
            pys = word_to_pinyins.get(w)
            if not pys:
                continue
            py = pys[0]
            homs = [(cw, cw_w) for cw, cw_w in pinyin_to_words.get(py, []) if len(cw) == len(w)]
            if len(homs) < 2:
                continue
            gkey = (ctx, py, len(w))
            if gkey in seen_group_keys:
                continue
            seen_group_keys.add(gkey)
            # Top-M by dict weight, ensuring any observed word in this context is included
            cands = [cw for cw, _ in homs[: args.max_homophones]]
            for obs_w in cmap:
                if obs_w not in cands and len(obs_w) == len(w) and py in word_to_pinyins.get(obs_w, ()):
                    cands.append(obs_w)
            cands = cands[: args.max_homophones + 2]
            if len(cands) < 2:
                continue
            emp_map = {cw: int(cmap.get(cw, 0)) for cw in cands}
            max_cnt = max(emp_map.values())
            emp_groups.append({
                "source": "observed",
                "context": ctx,
                "pinyin": py,
                "candidates": cands,
                "empCounts": emp_map,
                "maxEmpCount": max_cnt,
                "ctxFreq": int(ctx_freq[ctx]),
            })
            ctx_py_seen += 1

    # 2. Identify top confusable homophone pinyin groups strictly from train-fit word frequencies
    #    (no test/val leakage!). Score confusability by min(freq(w1), freq(w2)) or total freq
    #    when pinyin has >= 2 frequent same-length words in train-fit!
    confusable_scores: List[Tuple[int, int, str, int, List[str]]] = []
    for py, wm in pinyin_to_words.items():
        by_len: Dict[int, List[Tuple[str, int]]] = defaultdict(list)
        for w, dict_w in wm:
            if 2 <= len(w) <= 3:
                by_len[len(w)].append((w, dict_w))
        for wlen, items in by_len.items():
            if len(items) < 2:
                continue
            # Require top 2 competitors to both be known in dict and at least one seen in train-fit
            top_cands = [w for w, _ in items[: args.max_homophones]]
            freqs = sorted((int(word_freq.get(w, 0)) for w in top_cands), reverse=True)
            if freqs[0] < 5:
                continue
            # Confusability prioritizes cases where BOTH top-1 and top-2 occur in natural Chinese!
            second_freq = freqs[1] if len(freqs) > 1 else 0
            dict_second_w = items[1][1]
            # Combined score: natural co-occurrence + dict prominence of runner-up
            if second_freq >= 1 or dict_second_w >= 500:
                confusable_scores.append((
                    second_freq * 100 + min(freqs[0], 500) + min(dict_second_w // 100, 500),
                    freqs[0],
                    py,
                    wlen,
                    top_cands,
                ))
    confusable_scores.sort(key=lambda x: (-x[0], -x[1], x[2], x[3]))
    top_confusable = confusable_scores[: args.top_confusable_pinyins]

    print(
        f"  observed_groups={len(emp_groups)} (maxEmp>=2: {sum(1 for g in emp_groups if g['maxEmpCount'] >= 2)}, "
        f"maxEmp==1: {sum(1 for g in emp_groups if g['maxEmpCount'] == 1)}), "
        f"top_confusable_pinyins={len(top_confusable)}",
        flush=True,
    )

    out_dir = args.output_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    # Save artifacts
    (out_dir / "emp_groups.jsonl").write_text(
        "\n".join(json.dumps(g, ensure_ascii=False, separators=(",", ":")) for g in emp_groups) + "\n",
        encoding="utf-8",
    )
    (out_dir / "tune_eval.jsonl").write_text(
        "\n".join(json.dumps(g, ensure_ascii=False, separators=(",", ":")) for g in tune_eval) + "\n",
        encoding="utf-8",
    )
    # Save top frequent contexts (balanced across aishell & dialogue!)
    top_aishell_ctx = [
        ctx for ctx, _ in sorted(
            ((c, sum(m.values())) for c, m in domain_fit_counts["aishell"].items()),
            key=lambda kv: (-kv[1], kv[0]),
        )
    ]
    top_dialogue_ctx = [
        ctx for ctx, _ in sorted(
            ((c, sum(m.values())) for c, m in domain_fit_counts["dialogue"].items()),
            key=lambda kv: (-kv[1], kv[0]),
        )
    ]
    # Interleave top contexts from both domains + overall frequency
    top_contexts: List[str] = []
    seen_ctx = set()
    for i in range(max(len(top_aishell_ctx), len(top_dialogue_ctx))):
        if i < len(top_dialogue_ctx) and top_dialogue_ctx[i] not in seen_ctx:
            seen_ctx.add(top_dialogue_ctx[i])
            top_contexts.append(top_dialogue_ctx[i])
        if i < len(top_aishell_ctx) and top_aishell_ctx[i] not in seen_ctx:
            seen_ctx.add(top_aishell_ctx[i])
            top_contexts.append(top_aishell_ctx[i])
        if len(top_contexts) >= args.max_mine_contexts:
            break

    (out_dir / "top_contexts.json").write_text(
        json.dumps(
            [{"context": c, "freq": int(ctx_freq[c])} for c in top_contexts],
            ensure_ascii=False,
            indent=None,
            separators=(",", ":"),
        ) + "\n",
        encoding="utf-8",
    )
    (out_dir / "top_confusable_pinyins.json").write_text(
        json.dumps(
            [
                {"pinyin": py, "len": wlen, "score": sc, "candidates": cands}
                for sc, _, py, wlen, cands in top_confusable
            ],
            ensure_ascii=False,
            separators=(",", ":"),
        ) + "\n",
        encoding="utf-8",
    )
    (out_dir / "fit_emp_counts.json").write_text(
        json.dumps(
            {
                "formatVersion": 1,
                "splitUsed": "strictly train/dev excluding internal 5% tune & all acceptance/test/val splits",
                "table": full_emp_counts,
            },
            ensure_ascii=False,
            separators=(",", ":"),
        ) + "\n",
        encoding="utf-8",
    )

    summary = {
        "aishellDevClauses": len(aishell_clauses),
        "kdconvTrainClauses": len(kdconv_clauses),
        "crosswozTrainClauses": len(crosswoz_clauses),
        "fitClauses": fit_clauses,
        "tuneClauses": tune_clauses,
        "fitContexts": len(fit_counts),
        "fitTotalPairs": sum(len(v) for v in fit_counts.values()),
        "observedHomophoneGroups": len(emp_groups),
        "observedMaxEmpGe2": sum(1 for g in emp_groups if g["maxEmpCount"] >= 2),
        "observedMaxEmpEq1": sum(1 for g in emp_groups if g["maxEmpCount"] == 1),
        "topContextsSaved": len(top_contexts),
        "topConfusablePinyinsSaved": len(top_confusable),
        "tuneEvalCount": len(tune_eval),
        "acceptanceLeakage": False,
    }
    (out_dir / "mine_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
