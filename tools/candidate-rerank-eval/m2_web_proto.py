#!/usr/bin/env python3
"""Offline M2 web-teacher stability & position-bias prototype.

- Subcommand `generate`: builds a frozen set of homophone candidate-scoring requests
  from M1 synthetic dev sentences + read-only Rime dicts, and emits Order A (shuffled)
  and Order B (reversed) web prompts.
- Subcommand `score`: evaluates two web-model TSV outputs (A and B) for format compliance,
  hallucinated candidates, A/B Top-1 flip rate, position bias, and dev target agreement.

Strictly offline development tooling. Always marks outputs as syntheticOnly=True,
independentAcceptanceEligible=False, and canAdvanceToC1C=False.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import random
import re
from collections import defaultdict
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

CJK_ONLY_RE = re.compile(r"[^\u4e00-\u9fff]")


def load_weighted_dicts(dict_paths: Sequence[Path]) -> Tuple[Dict[str, Tuple[str, int]], Dict[str, List[Tuple[str, int]]]]:
    """Return word -> (best_py, best_weight) and py -> sorted list of (word, weight)."""
    word_best: Dict[str, Tuple[str, int]] = {}
    py_map: Dict[str, Dict[str, int]] = defaultdict(dict)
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
                py = parts[1].strip()
                if not word or not py or CJK_ONLY_RE.search(word):
                    continue
                weight = 0
                if len(parts) >= 3:
                    try:
                        weight = int(parts[2].strip())
                    except ValueError:
                        weight = 0
                if word not in word_best or weight > word_best[word][1]:
                    word_best[word] = (py, weight)
                prev_w = py_map[py].get(word, -1)
                if weight > prev_w:
                    py_map[py][word] = weight

    py_sorted: Dict[str, List[Tuple[str, int]]] = {}
    for py, wdict in py_map.items():
        if len(wdict) >= 2:
            py_sorted[py] = sorted(wdict.items(), key=lambda kv: (-kv[1], kv[0]))
    return word_best, py_sorted


def greedy_segment(text: str, word_best: Dict[str, Tuple[str, int]]) -> List[str]:
    out: List[str] = []
    i = 0
    n = len(text)
    while i < n:
        matched = None
        for length in (4, 3, 2):
            if i + length <= n and text[i : i + length] in word_best:
                matched = text[i : i + length]
                break
        if matched is not None:
            out.append(matched)
            i += len(matched)
        else:
            out.append(text[i])
            i += 1
    return out


def format_prompt(requests: Sequence[dict], order_key: str, batch_label: str) -> str:
    lines = [
        f"请作为中文拼音输入法候选重排评测助手，完成以下 {len(requests)} 组候选词排序任务（批次 {batch_label}）。",
        "",
        "规则：",
        "1. 根据给定的【前文】和【拼音】，对【候选词】按自然、符合日常表达的程度从高到低排序。",
        "2. 只能使用每组给定的候选词编号（例如 1,2,3），禁止新增、改写或删减任何候选词。",
        "3. 每组之间相互独立，不要参考其他组。",
        "4. 严格只输出一个 TSV 代码块（不要任何解释文字），表头固定为：",
        "req_id\trank_order\tconfidence",
        "其中 rank_order 用英文逗号分隔编号（最推荐的放最前面，如 2,1,3），confidence 填 high / medium / low。",
        "",
        "任务列表：",
    ]
    for r in requests:
        opts = r[order_key]
        opt_str = " | ".join(f"{idx+1}:{w}" for idx, w in enumerate(opts))
        lines.append(f"{r['req_id']}\t前文={r['context']}\t拼音={r['pinyin']}\t候选={opt_str}")
    return "\n".join(lines) + "\n"


def cmd_generate(args: argparse.Namespace) -> int:
    word_best, py_sorted = load_weighted_dicts(args.dicts)
    seen_sentences = set()
    dev_rows = []
    for line in args.merged_jsonl.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        r = json.loads(line)
        if r.get("split") != "dev":
            continue
        txt = r["cjk_text"]
        if txt in seen_sentences:
            continue
        seen_sentences.add(txt)
        dev_rows.append(r)

    rng = random.Random(args.seed)
    candidates_pool = []
    seen_keys = set()
    for r in dev_rows:
        txt = r["cjk_text"]
        segs = greedy_segment(txt, word_best)
        for i in range(1, len(segs)):
            target = segs[i]
            if len(target) < 2 or len(target) > 3:
                continue
            info = word_best.get(target)
            if not info:
                continue
            py, _ = info
            alts = py_sorted.get(py)
            if not alts or len(alts) < 2:
                continue
            ctx_raw = "".join(segs[:i])
            ctx = ctx_raw[-4:] if len(ctx_raw) > 4 else ctx_raw
            if len(ctx) < 2:
                continue
            key = (ctx, py)
            if key in seen_keys:
                continue
            # Pick up to 3 top-weighted competitors excluding target
            competitors = [w for w, _ in alts if w != target][: args.max_candidates - 1]
            if not competitors:
                continue
            seen_keys.add(key)
            all_opts = [target] + competitors
            order_a = list(all_opts)
            rng.shuffle(order_a)
            order_b = list(reversed(order_a))
            candidates_pool.append(
                {
                    "context": ctx,
                    "pinyin": py,
                    "target_dev_hint": target,
                    "source_sentence": txt,
                    "topic_id": r["topic_id"],
                    "source_label": r["source_label"],
                    "order_a": order_a,
                    "order_b": order_b,
                }
            )

    rng.shuffle(candidates_pool)
    selected = candidates_pool[: args.count]
    for idx, item in enumerate(selected, start=1):
        item["req_id"] = f"m2_{idx:03d}"

    args.output_dir.mkdir(parents=True, exist_ok=True)
    frozen = {
        "formatVersion": 1,
        "syntheticOnly": True,
        "independentAcceptanceEligible": False,
        "canAdvanceToC1C": False,
        "seed": args.seed,
        "requestedCount": args.count,
        "selectedCount": len(selected),
        "poolCount": len(candidates_pool),
        "requests": selected,
    }
    frozen_text = json.dumps(frozen, ensure_ascii=False, indent=2) + "\n"
    frozen_path = args.output_dir / "requests-frozen.json"
    frozen_path.write_text(frozen_text, encoding="utf-8")
    frozen_sha = hashlib.sha256(frozen_text.encode("utf-8")).hexdigest()

    prompt_a = format_prompt(selected, "order_a", "A")
    prompt_b = format_prompt(selected, "order_b", "B")
    args.prompt_a.write_text(prompt_a, encoding="utf-8")
    args.prompt_b.write_text(prompt_b, encoding="utf-8")

    print(
        json.dumps(
            {
                "frozen": str(frozen_path),
                "frozenSha256": frozen_sha,
                "poolCount": len(candidates_pool),
                "selectedCount": len(selected),
                "promptA": str(args.prompt_a),
                "promptB": str(args.prompt_b),
                "canAdvanceToC1C": False,
            },
            ensure_ascii=False,
        )
    )
    return 0


def parse_ranking(path: Path, req_map: Dict[str, dict], order_key: str) -> Tuple[Dict[str, List[str]], List[dict]]:
    parsed: Dict[str, List[str]] = {}
    errors: List[dict] = []
    text = path.read_text(encoding="utf-8")
    reader = csv.DictReader(text.splitlines(), delimiter="\t")
    if reader.fieldnames is None or "req_id" not in reader.fieldnames or "rank_order" not in reader.fieldnames:
        raise ValueError(f"{path}: expected header containing req_id and rank_order, got {reader.fieldnames}")
    for line_no, row in enumerate(reader, start=2):
        rid = (row.get("req_id") or "").strip()
        raw_order = (row.get("rank_order") or "").strip()
        if rid not in req_map:
            errors.append({"line": line_no, "req_id": rid, "reason": "unknown-req-id"})
            continue
        opts = req_map[rid][order_key]
        parts = [p.strip() for p in raw_order.split(",") if p.strip()]
        try:
            idxs = [int(p) for p in parts]
        except ValueError:
            errors.append({"line": line_no, "req_id": rid, "reason": "non-integer-rank"})
            continue
        if len(idxs) != len(opts) or set(idxs) != set(range(1, len(opts) + 1)):
            errors.append({"line": line_no, "req_id": rid, "reason": "invalid-permutation", "got": idxs})
            continue
        parsed[rid] = [opts[i - 1] for i in idxs]
    return parsed, errors


def cmd_score(args: argparse.Namespace) -> int:
    frozen = json.loads(args.frozen.read_text(encoding="utf-8"))
    req_map = {r["req_id"]: r for r in frozen["requests"]}
    res_a, err_a = parse_ranking(args.result_a, req_map, "order_a")
    res_b, err_b = parse_ranking(args.result_b, req_map, "order_b")

    common = sorted(set(res_a.keys()) & set(res_b.keys()))
    exact_order_match = 0
    top1_match = 0
    top1_flip = 0
    pick_first_in_a = 0
    pick_first_in_b = 0
    dev_target_top1_a = 0
    dev_target_top1_b = 0
    flips = []

    for rid in common:
        ra = res_a[rid]
        rb = res_b[rid]
        req = req_map[rid]
        if ra == rb:
            exact_order_match += 1
        if ra[0] == rb[0]:
            top1_match += 1
        else:
            top1_flip += 1
            flips.append(
                {
                    "req_id": rid,
                    "context": req["context"],
                    "pinyin": req["pinyin"],
                    "top1_a": ra[0],
                    "top1_b": rb[0],
                    "dev_hint": req["target_dev_hint"],
                }
            )
        if ra[0] == req["order_a"][0]:
            pick_first_in_a += 1
        if rb[0] == req["order_b"][0]:
            pick_first_in_b += 1
        if ra[0] == req["target_dev_hint"]:
            dev_target_top1_a += 1
        if rb[0] == req["target_dev_hint"]:
            dev_target_top1_b += 1

    n = len(common)
    report = {
        "formatVersion": 1,
        "syntheticOnly": True,
        "independentAcceptanceEligible": False,
        "canAdvanceToC1C": False,
        "note": "dev_hint 来自 M1 合成句，仅用于稳定性/偏见诊断，不是独立验收真值。",
        "totalFrozen": len(req_map),
        "parsedA": len(res_a),
        "parsedB": len(res_b),
        "errorsA": err_a,
        "errorsB": err_b,
        "comparableCount": n,
        "exactOrderAgreementRate": round(exact_order_match / n, 4) if n else None,
        "top1AgreementRate": round(top1_match / n, 4) if n else None,
        "top1FlipRate": round(top1_flip / n, 4) if n else None,
        "pickShownFirstRateA": round(pick_first_in_a / n, 4) if n else None,
        "pickShownFirstRateB": round(pick_first_in_b / n, 4) if n else None,
        "devHintTop1RateA": round(dev_target_top1_a / n, 4) if n else None,
        "devHintTop1RateB": round(dev_target_top1_b / n, 4) if n else None,
        "flipSamples": flips[:15],
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="M2 web-teacher stability & position-bias prototype")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_gen = sub.add_parser("generate")
    p_gen.add_argument("--merged-jsonl", type=Path, required=True)
    p_gen.add_argument("--dict", dest="dicts", action="append", type=Path, required=True)
    p_gen.add_argument("--count", type=int, default=40)
    p_gen.add_argument("--max-candidates", type=int, default=4)
    p_gen.add_argument("--seed", type=int, default=42)
    p_gen.add_argument("--output-dir", type=Path, required=True)
    p_gen.add_argument("--prompt-a", type=Path, required=True)
    p_gen.add_argument("--prompt-b", type=Path, required=True)
    p_gen.set_defaults(func=cmd_generate)

    p_sc = sub.add_parser("score")
    p_sc.add_argument("--frozen", type=Path, required=True)
    p_sc.add_argument("--result-a", type=Path, required=True)
    p_sc.add_argument("--result-b", type=Path, required=True)
    p_sc.add_argument("--output", type=Path, required=True)
    p_sc.set_defaults(func=cmd_score)

    args = parser.parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
