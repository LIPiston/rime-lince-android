#!/usr/bin/env python3
"""Offline M1 web-generated synthetic sentence intake, dedup, and collocation counter.

Strictly isolated from natural corpora and independent acceptance sets:
- Preserves explicit source labels (e.g., synthetic-web-qwen, synthetic-web-doubao).
- Never mixes synthetic counts into Tatoeba / natural counts.
- Always marks outputs as synthetic_only=True, independentAcceptanceEligible=False,
  and canAdvanceToC1C=False.
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
from collections import Counter, defaultdict
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Set, Tuple

ALLOWED_PUNCT_RE = re.compile(r"[^\u4e00-\u9fff，。？！、；：]")
CLAUSE_SPLIT_RE = re.compile(r"[^\u4e00-\u9fff]+")
CJK_ONLY_RE = re.compile(r"[^\u4e00-\u9fff]")
EXPECTED_HEADER = ["id", "topic_id", "text"]


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    return sha256_bytes(path.read_bytes())


def cjk_only(text: str) -> str:
    return CJK_ONLY_RE.sub("", text)


def split_clauses(text: str) -> List[str]:
    return [c for c in CLAUSE_SPLIT_RE.split(text) if c]


def char_bigrams(text: str) -> Set[str]:
    if len(text) < 2:
        return {text} if text else set()
    return {text[i : i + 2] for i in range(len(text) - 1)}


def topic_split(topic_id: str) -> str:
    bucket = int(hashlib.sha256(topic_id.encode("utf-8")).hexdigest()[:8], 16) % 100
    return "dev" if bucket < 20 else "train"


def load_rime_dicts(dict_paths: Sequence[Path]) -> Tuple[Dict[str, Set[str]], Dict[str, Set[str]]]:
    word_to_py: Dict[str, Set[str]] = defaultdict(set)
    py_to_words: Dict[str, Set[str]] = defaultdict(set)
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
                word_to_py[word].add(py)
                py_to_words[py].add(word)
    return word_to_py, py_to_words


def greedy_segment(clause: str, word_to_py: Dict[str, Set[str]]) -> List[str]:
    """Deterministic greedy longest-match (2..4 chars). Approximate, not Rime's graph segmenter."""
    out: List[str] = []
    i = 0
    n = len(clause)
    while i < n:
        matched = None
        for length in (4, 3, 2):
            if i + length <= n and clause[i : i + length] in word_to_py:
                matched = clause[i : i + length]
                break
        if matched is not None:
            out.append(matched)
            i += len(matched)
        else:
            out.append(clause[i])
            i += 1
    return out


def parse_input_spec(spec: str) -> Tuple[str, Path]:
    if "=" not in spec:
        raise ValueError(f"Expected LABEL=PATH, got: {spec}")
    label, raw_path = spec.split("=", 1)
    label = label.strip()
    if not label:
        raise ValueError(f"Empty source label in: {spec}")
    return label, Path(raw_path.strip())


def discover_inputs(input_dir: Path) -> List[Tuple[str, Path]]:
    found: List[Tuple[str, Path]] = []
    for path in sorted(input_dir.glob("*.tsv")):
        stem = path.stem
        # Allow filenames like synthetic-web-qwen__batch01.tsv or synthetic-web-qwen.tsv
        label = stem.split("__", 1)[0].strip()
        if label:
            found.append((label, path))
    return found


def build_m1_bundle(
    inputs: Sequence[Tuple[str, Path]],
    dict_paths: Sequence[Path],
    near_dup_threshold: float = 0.45,
    top4_entries_path: Optional[Path] = None,
) -> Tuple[List[dict], dict, dict]:
    if not inputs:
        raise ValueError("No input TSV files provided")

    word_to_py: Dict[str, Set[str]] = {}
    py_to_words: Dict[str, Set[str]] = {}
    if dict_paths:
        word_to_py, py_to_words = load_rime_dicts(dict_paths)

    top4_entries: Dict[str, list] = {}
    if top4_entries_path is not None:
        top4_entries = json.loads(top4_entries_path.read_text(encoding="utf-8"))

    file_manifests: List[dict] = []
    accepted_rows: List[dict] = []
    rejected_rows: List[dict] = []
    seen_ids_by_source: Dict[str, Set[str]] = defaultdict(set)
    seen_cjk_by_source: Dict[str, Set[str]] = defaultdict(set)

    for label, path in inputs:
        raw_bytes = path.read_bytes()
        fsha = sha256_bytes(raw_bytes)
        file_manifests.append(
            {
                "source_label": label,
                "path": path.name,
                "bytes": len(raw_bytes),
                "sha256": fsha,
            }
        )
        text_content = raw_bytes.decode("utf-8")
        reader = csv.DictReader(text_content.splitlines(), delimiter="\t")
        if reader.fieldnames != EXPECTED_HEADER:
            raise ValueError(f"{path}: expected header {EXPECTED_HEADER}, got {reader.fieldnames}")
        for line_no, row in enumerate(reader, start=2):
            rid = (row.get("id") or "").strip()
            topic_id = (row.get("topic_id") or "").strip()
            raw_text = (row.get("text") or "").strip()
            if not rid or not topic_id or not raw_text:
                rejected_rows.append(
                    {"source_label": label, "file": path.name, "line": line_no, "reason": "missing-required-field"}
                )
                continue
            if ALLOWED_PUNCT_RE.search(raw_text):
                rejected_rows.append(
                    {"source_label": label, "file": path.name, "line": line_no, "reason": "disallowed-characters", "id": rid}
                )
                continue
            norm = cjk_only(raw_text)
            if not norm:
                rejected_rows.append(
                    {"source_label": label, "file": path.name, "line": line_no, "reason": "empty-after-normalization", "id": rid}
                )
                continue
            if rid in seen_ids_by_source[label]:
                rejected_rows.append(
                    {"source_label": label, "file": path.name, "line": line_no, "reason": "duplicate-id-in-source", "id": rid}
                )
                continue
            seen_ids_by_source[label].add(rid)
            if norm in seen_cjk_by_source[label]:
                rejected_rows.append(
                    {"source_label": label, "file": path.name, "line": line_no, "reason": "duplicate-text-in-source", "id": rid}
                )
                continue
            seen_cjk_by_source[label].add(norm)
            accepted_rows.append(
                {
                    "source_label": label,
                    "raw_id": rid,
                    "topic_id": topic_id,
                    "split": topic_split(topic_id),
                    "raw_text": raw_text,
                    "cjk_text": norm,
                    "file_sha256": fsha,
                    "synthetic_only": True,
                }
            )

    # Near-duplicate detection (within source and across sources)
    bg_cache = [char_bigrams(r["cjk_text"]) for r in accepted_rows]
    within_near_dups: List[dict] = []
    cross_near_dups: List[dict] = []
    for i in range(len(accepted_rows)):
        ri = accepted_rows[i]
        bi = bg_cache[i]
        for j in range(i + 1, len(accepted_rows)):
            rj = accepted_rows[j]
            bj = bg_cache[j]
            union = len(bi | bj)
            jac = (len(bi & bj) / union) if union else 0.0
            if jac >= near_dup_threshold:
                entry = {
                    "a_source": ri["source_label"],
                    "a_id": ri["raw_id"],
                    "a_text": ri["cjk_text"],
                    "b_source": rj["source_label"],
                    "b_id": rj["raw_id"],
                    "b_text": rj["cjk_text"],
                    "jaccard": round(jac, 3),
                }
                if ri["source_label"] == rj["source_label"]:
                    within_near_dups.append(entry)
                else:
                    cross_near_dups.append(entry)

    # Per-source collocation counts & dict stats
    pair_counts_by_source: Dict[str, Dict[str, Dict[str, int]]] = defaultdict(lambda: defaultdict(Counter))
    source_stats: Dict[str, dict] = {}
    rows_by_source: Dict[str, List[dict]] = defaultdict(list)
    for r in accepted_rows:
        rows_by_source[r["source_label"]].append(r)

    all_homophone_examples: List[dict] = []
    for label, srows in sorted(rows_by_source.items()):
        topics = Counter(r["topic_id"] for r in srows)
        splits = Counter(r["split"] for r in srows)
        lengths = [len(r["cjk_text"]) for r in srows]
        punct_count = sum(1 for r in srows if CJK_ONLY_RE.search(r["raw_text"]))
        seg_tokens = 0
        homophone_tokens = 0
        unique_pairs: Set[Tuple[str, str]] = set()
        homophone_context_pairs: Set[Tuple[str, str, str]] = set()
        for r in srows:
            for cl in split_clauses(r["raw_text"]):
                if not word_to_py:
                    continue
                segs = greedy_segment(cl, word_to_py)
                for idx, token in enumerate(segs):
                    seg_tokens += 1
                    pys = word_to_py.get(token, set())
                    has_homophone = len(token) >= 2 and any(len(py_to_words[p]) >= 2 for p in pys)
                    if has_homophone:
                        homophone_tokens += 1
                    if idx > 0:
                        ctx = segs[idx - 1]
                        pair_counts_by_source[label][ctx][token] += 1
                        unique_pairs.add((ctx, token))
                        if has_homophone:
                            best_py = max(pys, key=lambda p: len(py_to_words[p]))
                            homophone_context_pairs.add((ctx, best_py, token))
                            if len(all_homophone_examples) < 20:
                                all_homophone_examples.append(
                                    {
                                        "source_label": label,
                                        "ctx": ctx,
                                        "target": token,
                                        "pinyin": best_py,
                                        "alt_count": len(py_to_words[best_py]) - 1,
                                    }
                                )
        top4_ctx_hits = 0
        top4_pair_hits = 0
        if top4_entries:
            for ctx, w in unique_pairs:
                cands = top4_entries.get(ctx)
                if cands:
                    top4_ctx_hits += 1
                    if any(c.get("candidate") == w for c in cands):
                        top4_pair_hits += 1
        source_stats[label] = {
            "accepted_rows": len(srows),
            "topic_counts": dict(sorted(topics.items())),
            "split_counts": dict(sorted(splits.items())),
            "punct_rows": punct_count,
            "length_min": min(lengths),
            "length_max": max(lengths),
            "length_avg": round(sum(lengths) / len(lengths), 2),
            "segmented_tokens": seg_tokens,
            "multi_char_homophone_tokens": homophone_tokens,
            "unique_adjacent_pairs": len(unique_pairs),
            "homophone_context_pairs": len(homophone_context_pairs),
            "top4_entries_ctx_hits": top4_ctx_hits if top4_entries else None,
            "top4_entries_pair_hits": top4_pair_hits if top4_entries else None,
        }

    # Exact cross-source text overlap
    cross_exact_overlap = 0
    source_labels = sorted(rows_by_source.keys())
    for i in range(len(source_labels)):
        si = seen_cjk_by_source[source_labels[i]]
        for j in range(i + 1, len(source_labels)):
            sj = seen_cjk_by_source[source_labels[j]]
            cross_exact_overlap += len(si & sj)

    serialized_pairs = {
        "formatVersion": 1,
        "syntheticOnly": True,
        "naturalCorpusMerged": False,
        "independentAcceptanceEligible": False,
        "canAdvanceToC1C": False,
        "segmentationMethod": "greedy-longest-match-2-to-4-chars" if word_to_py else "none",
        "sources": {
            label: {ctx: dict(sorted(next_map.items())) for ctx, next_map in sorted(ctx_map.items())}
            for label, ctx_map in sorted(pair_counts_by_source.items())
        },
    }

    report = {
        "formatVersion": 1,
        "syntheticOnly": True,
        "naturalCorpusMerged": False,
        "independentAcceptanceEligible": False,
        "canAdvanceToC1C": False,
        "nearDupThreshold": near_dup_threshold,
        "inputManifest": file_manifests,
        "totalAcceptedRows": len(accepted_rows),
        "totalRejectedRows": len(rejected_rows),
        "rejectedSamples": rejected_rows[:20],
        "sourceStats": source_stats,
        "crossSourceExactTextOverlap": cross_exact_overlap,
        "withinSourceNearDupCount": len(within_near_dups),
        "crossSourceNearDupCount": len(cross_near_dups),
        "nearDupSamples": (within_near_dups + cross_near_dups)[:20],
        "homophoneContextExamples": all_homophone_examples,
    }
    return accepted_rows, serialized_pairs, report


def write_exclusive(path: Path, content: str, force: bool) -> None:
    if path.exists() and not force:
        raise FileExistsError(f"Refusing to overwrite existing output: {path} (use --force to overwrite)")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="M1 web synthetic corpus intake, dedup, and collocation tool")
    parser.add_argument("--input-spec", action="append", default=[], help="LABEL=PATH to TSV file (repeatable)")
    parser.add_argument("--input-dir", type=Path, help="Directory containing <label>[__batch].tsv files")
    parser.add_argument("--dict", dest="dicts", action="append", type=Path, default=[], help="Read-only Rime .dict.yaml")
    parser.add_argument("--top4-entries", type=Path, help="Optional read-only prediction entries.json for overlap stats")
    parser.add_argument("--near-dup-threshold", type=float, default=0.45)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--force", action="store_true", help="Allow overwriting outputs in --output-dir")
    args = parser.parse_args(argv)

    inputs: List[Tuple[str, Path]] = [parse_input_spec(s) for s in args.input_spec]
    if args.input_dir is not None:
        inputs.extend(discover_inputs(args.input_dir))
    if not inputs:
        parser.error("Provide at least one --input-spec or --input-dir with .tsv files")

    rows, pair_counts, report = build_m1_bundle(
        inputs=inputs,
        dict_paths=args.dicts,
        near_dup_threshold=args.near_dup_threshold,
        top4_entries_path=args.top4_entries,
    )

    jsonl_text = "".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows)
    write_exclusive(args.output_dir / "merged-sentences.jsonl", jsonl_text, args.force)
    write_exclusive(
        args.output_dir / "pair-counts.json",
        json.dumps(pair_counts, ensure_ascii=False, indent=2) + "\n",
        args.force,
    )
    write_exclusive(
        args.output_dir / "m1-report.json",
        json.dumps(report, ensure_ascii=False, indent=2) + "\n",
        args.force,
    )
    print(
        json.dumps(
            {
                "outputDir": str(args.output_dir),
                "totalAcceptedRows": report["totalAcceptedRows"],
                "totalRejectedRows": report["totalRejectedRows"],
                "sources": {k: v["accepted_rows"] for k, v in report["sourceStats"].items()},
                "canAdvanceToC1C": report["canAdvanceToC1C"],
            },
            ensure_ascii=False,
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
