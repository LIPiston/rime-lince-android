#!/usr/bin/env python3
"""Conservative Top-5 exact (context, candidate) pair reranker prototype (A2).

Offline / shadow-ready reference implementation preserving the Android owner contract:
- Default-deny on missing/revoked privacy permission or invalid context.
- Only compares candidates within the existing Top-K (default 5) Rime menu.
- Never adds, drops, or edits candidate text; always preserves nativeIndex mapping.
- Reorders ONLY when max(count) >= min_count AND strictly beats original Top-1 count;
  all ties strictly preserve original Rime order.
- Echoes immutable snapshot identity (generation, revision, candidateVersion, schema,
  permissionRevision) and rejects stale/mismatched results in apply_if_current().
"""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import re
from collections import Counter, defaultdict
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

CJK_ONLY_RE = re.compile(r"[^\u4e00-\u9fff]")


def is_valid_context(context: Optional[str]) -> bool:
    return bool(context) and 1 <= len(context) <= 16 and not CJK_ONLY_RE.search(context)


def build_dev_pair_table(
    intake_tsv: Path,
    dict_paths: Sequence[Path],
    min_count: int = 2,
    max_per_context: int = 16,
) -> dict:
    """Build a compact bigram table strictly from development split (sha256(source_group)%100 >= 20)."""
    word_set = set()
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
                if len(parts) >= 2 and parts[0].strip() and not CJK_ONLY_RE.search(parts[0].strip()):
                    word_set.add(parts[0].strip())

    def seg(text: str) -> List[str]:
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

    counts: Dict[str, Counter] = defaultdict(Counter)
    dev_sentences = 0
    dev_speakers = set()
    with intake_tsv.open("r", encoding="utf-8") as f:
        for r in csv.DictReader(f, delimiter="\t"):
            spk = (r.get("source_group") or "").strip()
            text = (r.get("text") or "").strip()
            if not spk or not text or CJK_ONLY_RE.search(text):
                continue
            bucket = int(hashlib.sha256(spk.encode("utf-8")).hexdigest()[:8], 16) % 100
            if bucket < 20:
                continue  # strictly exclude acceptance split!
            dev_sentences += 1
            dev_speakers.add(spk)
            toks = seg(text)
            for i in range(1, len(toks)):
                ctx, w = toks[i - 1], toks[i]
                if 2 <= len(ctx) <= 4 and 2 <= len(w) <= 3:
                    counts[ctx][w] += 1

    compact: Dict[str, Dict[str, int]] = {}
    pair_count = 0
    for ctx, cmap in sorted(counts.items()):
        kept = [(w, c) for w, c in cmap.most_common(max_per_context) if c >= min_count]
        if kept:
            compact[ctx] = {w: c for w, c in sorted(kept, key=lambda kv: (-kv[1], kv[0]))}
            pair_count += len(kept)

    return {
        "formatVersion": 1,
        "kind": "conservative-exact-pair-table",
        "splitUsed": "development-only (bucket 20..99)",
        "acceptanceLeakage": False,
        "minCount": min_count,
        "maxPerContext": max_per_context,
        "devSpeakers": len(dev_speakers),
        "devSentences": dev_sentences,
        "contextCount": len(compact),
        "pairCount": pair_count,
        "table": compact,
    }


def shadow_rerank(
    snapshot: dict,
    pair_table: Dict[str, Dict[str, int]],
    min_count: int = 2,
    top_k: int = 5,
) -> dict:
    """Compute conservative Top-K rerank proposal without mutating the snapshot."""
    identity = {
        "generation": snapshot["generation"],
        "revision": snapshot["revision"],
        "candidateVersion": snapshot["candidateVersion"],
        "schema": snapshot["schema"],
        "permissionRevision": snapshot["permissionRevision"],
    }
    candidates = list(snapshot.get("candidates") or [])
    if not snapshot.get("permissionAllowed", False):
        return {**identity, "applied": False, "reason": "permission-denied", "displayOrder": candidates}
    context = snapshot.get("context")
    if not is_valid_context(context):
        return {**identity, "applied": False, "reason": "invalid-context", "displayOrder": candidates}
    if len(candidates) < 2:
        return {**identity, "applied": False, "reason": "too-few-candidates", "displayOrder": candidates}
    seen_native = set()
    for c in candidates:
        ni = c.get("nativeIndex")
        if not isinstance(ni, int) or ni < 0 or ni in seen_native:
            return {**identity, "applied": False, "reason": "invalid-native-index", "displayOrder": candidates}
        seen_native.add(ni)

    cmap = pair_table.get(context)
    if not cmap:
        return {**identity, "applied": False, "reason": "unknown-context", "displayOrder": candidates}

    window = candidates[:top_k]
    tail = candidates[top_k:]
    # Compare only candidates matching Top-1 character length so a shorter
    # prefix candidate can never be promoted over a longer full-coverage word.
    top1_len = len(window[0]["text"])
    scores = [int(cmap.get(c["text"], 0)) if len(c["text"]) == top1_len else 0 for c in window]
    best = max(scores)
    if best < min_count or best <= scores[0]:
        return {**identity, "applied": False, "reason": "no-strict-evidence-over-top1", "displayOrder": candidates}

    order_indices = sorted(range(len(window)), key=lambda i: (-scores[i], i))
    reordered = [window[i] for i in order_indices] + tail
    return {
        **identity,
        "applied": True,
        "reason": "strict-pair-evidence",
        "top1Score": best,
        "originalTop1Score": scores[0],
        "displayOrder": reordered,
    }


def apply_if_current(current_snapshot: dict, proposal: dict) -> dict:
    """Apply proposal only if snapshot identity and permission revision match exactly."""
    for field in ("generation", "revision", "candidateVersion", "schema", "permissionRevision"):
        if current_snapshot.get(field) != proposal.get(field):
            return {"applied": False, "reason": f"stale-{field}", "displayOrder": list(current_snapshot.get("candidates") or [])}
    if not current_snapshot.get("permissionAllowed", False):
        return {"applied": False, "reason": "permission-revoked", "displayOrder": list(current_snapshot.get("candidates") or [])}
    if not proposal.get("applied", False):
        return {"applied": False, "reason": proposal.get("reason", "not-applied"), "displayOrder": list(current_snapshot.get("candidates") or [])}

    cur_cands = list(current_snapshot.get("candidates") or [])
    prop_cands = list(proposal.get("displayOrder") or [])
    cur_pairs = sorted((c["nativeIndex"], c["text"]) for c in cur_cands)
    prop_pairs = sorted((c["nativeIndex"], c["text"]) for c in prop_cands)
    if cur_pairs != prop_pairs:
        return {"applied": False, "reason": "candidate-set-mismatch", "displayOrder": cur_cands}
    return {"applied": True, "reason": proposal["reason"], "displayOrder": prop_cands}


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Build compact conservative dev-only pair table (A2)")
    parser.add_argument("--intake", type=Path, required=True)
    parser.add_argument("--dict", dest="dicts", action="append", type=Path, required=True)
    parser.add_argument("--min-count", type=int, default=2)
    parser.add_argument("--max-per-context", type=int, default=16)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)

    doc = build_dev_pair_table(args.intake, args.dicts, args.min_count, args.max_per_context)
    payload = json.dumps(doc, ensure_ascii=False, separators=(",", ":")) + "\n"
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(payload, encoding="utf-8")
    print(
        json.dumps(
            {
                "output": str(args.output),
                "bytes": len(payload.encode("utf-8")),
                "sha256": hashlib.sha256(payload.encode("utf-8")).hexdigest(),
                "contextCount": doc["contextCount"],
                "pairCount": doc["pairCount"],
                "minCount": doc["minCount"],
            },
            ensure_ascii=False,
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
