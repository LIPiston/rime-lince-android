#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Fast exact neural teacher scorer for dense (top_contexts x top_confusable_pinyins) grids.

Uses prefix KV-caching when encode(prefix + ctx + cand) == encode(prefix + ctx) + encode(cand)
(true for most CJK BPE splits) and falls back to exact full-sequence scoring whenever a BPE
token merges across the ctx|cand boundary, guaranteeing exact log-likelihood equivalence.
"""
from __future__ import annotations

import argparse
import json
import time
from pathlib import Path
from typing import Dict, List, Set, Tuple

import torch
import torch.nn.functional as F
from transformers import AutoModelForCausalLM, AutoTokenizer
from transformers.cache_utils import DynamicCache

import sys
sys.path.insert(0, str(Path(__file__).resolve().parent))
from neural_teacher_score import resolve_prefix_ids, score_strings_exact


def clone_kv_cache_expand(past_key_values, batch_size: int):
    """Expand a batch=1 DynamicCache to batch_size without modifying the original."""
    expanded = DynamicCache()
    for layer_idx, layer in enumerate(past_key_values.layers):
        k = layer.keys
        v = layer.values
        expanded.update(k.expand(batch_size, -1, -1, -1).contiguous(), v.expand(batch_size, -1, -1, -1).contiguous(), layer_idx)
    return expanded


def score_single_context_kv(
    model,
    pad_id: int,
    ctx_ids: List[int],
    cand_id_items: List[Tuple[str, List[int]]],
    batch_size: int,
    device: str,
) -> Dict[str, float]:
    """Return exact log P(cand | prefix + ctx) for all non-merging candidates sharing ctx_ids."""
    results: Dict[str, float] = {}
    if not cand_id_items:
        return results

    with torch.inference_mode():
        ctx_tensor = torch.tensor([ctx_ids], dtype=torch.long, device=device)
        ctx_out = model(input_ids=ctx_tensor, use_cache=True)
        # Logits at last token of ctx predict the FIRST token of cand!
        first_token_logp = F.log_softmax(ctx_out.logits[0, -1, :], dim=-1).float()
        base_kv = ctx_out.past_key_values

        # Candidates of length 1 need NO second forward pass at all!
        multi: List[Tuple[str, List[int]]] = []
        for cand, ids in cand_id_items:
            if len(ids) == 1:
                results[cand] = float(first_token_logp[ids[0]].item())
            else:
                multi.append((cand, ids))

        # Candidates of length >= 2: sort by length and reuse base_kv!
        if multi:
            multi.sort(key=lambda x: len(x[1]))
            # Group by exact length to avoid ANY padding overhead!
            i = 0
            while i < len(multi):
                L = len(multi[i][1])
                j = i
                while j < len(multi) and len(multi[j][1]) == L:
                    j += 1
                group = multi[i:j]
                i = j
                for start in range(0, len(group), batch_size):
                    chunk = group[start : start + batch_size]
                    bsz = len(chunk)
                    # We only need to feed ids[:-1] to predict ids[1:]!
                    inp = torch.tensor([ids[:-1] for _, ids in chunk], dtype=torch.long, device=device)
                    tgt = torch.tensor([ids[1:] for _, ids in chunk], dtype=torch.long, device=device)
                    # Build exact position_ids starting at len(ctx_ids)
                    pos = torch.arange(len(ctx_ids), len(ctx_ids) + L - 1, dtype=torch.long, device=device).unsqueeze(0).expand(bsz, -1)
                    kv = clone_kv_cache_expand(base_kv, bsz)
                    out = model(input_ids=inp, position_ids=pos, past_key_values=kv, use_cache=False)
                    nll = F.cross_entropy(
                        out.logits.reshape(-1, out.logits.size(-1)),
                        tgt.reshape(-1),
                        reduction="none",
                    ).float().reshape(bsz, L - 1)
                    rest_ll = (-nll.sum(dim=1)).cpu().tolist()
                    for (cand, ids), rll in zip(chunk, rest_ll):
                        results[cand] = float(first_token_logp[ids[0]].item() + rll)
    return results


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", default="Qwen/Qwen2.5-1.5B")
    parser.add_argument("--revision", default="8faed761d45a263340a0528343f099c05c9a4323")
    parser.add_argument("--prefix-mode", default="period")
    parser.add_argument("--distill-dir", type=Path, required=True)
    parser.add_argument("--observed-scores", type=Path, default=None)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--max-contexts", type=int, default=1200)
    parser.add_argument("--max-pinyins", type=int, default=600)
    parser.add_argument("--batch-size", type=int, default=512)
    parser.add_argument("--device", default="cuda")
    parser.add_argument("--verify-exact", type=int, default=0, help="Spot-check N boundary-free scores against uncached forward pass")
    args = parser.parse_args()

    print(f"Loading model {args.model} ({args.device}, bf16)...", flush=True)
    tokenizer = AutoTokenizer.from_pretrained(args.model, revision=args.revision, trust_remote_code=False)
    model = AutoModelForCausalLM.from_pretrained(
        args.model,
        revision=args.revision,
        dtype=torch.bfloat16,
        trust_remote_code=False,
    ).to(args.device)
    model.eval()
    pad_id = tokenizer.pad_token_id if tokenizer.pad_token_id is not None else tokenizer.eos_token_id
    prefix_ids = resolve_prefix_ids(tokenizer, args.prefix_mode)

    top_ctxs = json.loads((args.distill_dir / "top_contexts.json").read_text(encoding="utf-8"))[: args.max_contexts]
    top_pys = json.loads((args.distill_dir / "top_confusable_pinyins.json").read_text(encoding="utf-8"))[: args.max_pinyins]

    already: Set[Tuple[str, str, int]] = set()
    if args.observed_scores and args.observed_scores.exists():
        with args.observed_scores.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                r = json.loads(line)
                already.add((r["context"], r["pinyin"], len(r["candidates"][0])))

    unique_cands = sorted({w for p in top_pys for w in p["candidates"]})
    print(
        f"Grid: {len(top_ctxs)} contexts x {len(top_pys)} pinyins ({len(unique_cands)} unique cands), "
        f"skipping {len(already)} already-observed keys",
        flush=True,
    )

    cand_ids_map: Dict[str, List[int]] = {
        w: tokenizer.encode(w, add_special_tokens=False) for w in unique_cands
    }
    # Precompute unigram log-probs once (tiny set!).
    print("Scoring unigram log-probs...", flush=True)
    ll_uni = score_strings_exact(model, tokenizer, unique_cands, prefix_ids, args.batch_size, args.device)

    t0 = time.perf_counter()
    boundary_fallback_strs: List[str] = []
    # Keep track of contexts that have any non-empty group
    ctx_pending_pys: Dict[str, List[dict]] = {}
    ctx_needed_cands: Dict[str, Set[str]] = {}
    for ci in top_ctxs:
        ctx = ci["context"]
        pys = [p for p in top_pys if (ctx, p["pinyin"], p["len"]) not in already]
        if pys:
            ctx_pending_pys[ctx] = pys
            ctx_needed_cands[ctx] = {w for p in pys for w in p["candidates"]}

    # Score every context via KV-cache + collect boundary-merge fallbacks
    all_ctx_scores: Dict[str, Dict[str, float]] = {}
    ctx_freq_map = {ci["context"]: ci["freq"] for ci in top_ctxs}
    fallback_items: List[Tuple[str, str]] = []
    ctx_prefix_ll: Dict[str, float] = {}

    for idx, (ctx, pys) in enumerate(ctx_pending_pys.items()):
        pctx_ids = prefix_ids + tokenizer.encode(ctx, add_special_tokens=False)
        needed = sorted(ctx_needed_cands[ctx])
        fast_items: List[Tuple[str, List[int]]] = []
        for w in needed:
            joint_ids = prefix_ids + tokenizer.encode(ctx + w, add_special_tokens=False)
            expected = pctx_ids + cand_ids_map[w]
            if joint_ids == expected:
                fast_items.append((w, cand_ids_map[w]))
            else:
                fallback_items.append((ctx, w))
        scores = score_single_context_kv(model, pad_id, pctx_ids, fast_items, args.batch_size, args.device)
        all_ctx_scores[ctx] = scores
        if (idx + 1) % 100 == 0 or (idx + 1) == len(ctx_pending_pys):
            elapsed = time.perf_counter() - t0
            print(
                f"  KV scored {idx + 1}/{len(ctx_pending_pys)} contexts "
                f"({(idx + 1) / elapsed:.1f} ctx/s, {elapsed:.1f}s, boundary_fallbacks={len(fallback_items)})",
                flush=True,
            )

    # Exact fallback for boundary-merge pairs
    if fallback_items:
        print(f"Scoring {len(fallback_items)} boundary-merge pairs with exact uncached forward pass...", flush=True)
        fb_ctxs = sorted({c for c, _ in fallback_items})
        fb_joints = sorted({c + w for c, w in fallback_items})
        fb_ctx_ll = score_strings_exact(model, tokenizer, fb_ctxs, prefix_ids, args.batch_size, args.device)
        fb_joint_ll = score_strings_exact(model, tokenizer, fb_joints, prefix_ids, args.batch_size, args.device)
        for c, w in fallback_items:
            all_ctx_scores[c][w] = fb_joint_ll[c + w] - fb_ctx_ll[c]

    if args.verify_exact > 0:
        print(f"Spot-checking {args.verify_exact} KV-cached scores against exact uncached forward pass...", flush=True)
        sample_pairs = []
        for ctx, sc in all_ctx_scores.items():
            for w, val in sc.items():
                sample_pairs.append((ctx, w, val))
                if len(sample_pairs) >= args.verify_exact:
                    break
            if len(sample_pairs) >= args.verify_exact:
                break
        sc_ctxs = score_strings_exact(model, tokenizer, [c for c, _, _ in sample_pairs], prefix_ids, args.batch_size, args.device)
        sc_joints = score_strings_exact(model, tokenizer, [c + w for c, w, _ in sample_pairs], prefix_ids, args.batch_size, args.device)
        max_diff = max(abs((sc_joints[c + w] - sc_ctxs[c]) - v) for c, w, v in sample_pairs)
        print(f"  max |KV - exact| = {max_diff:.6f}", flush=True)

    args.output.parent.mkdir(parents=True, exist_ok=True)
    written = 0
    with args.output.open("w", encoding="utf-8") as f:
        for ctx, pys in ctx_pending_pys.items():
            cscores = all_ctx_scores[ctx]
            cfreq = ctx_freq_map[ctx]
            for p in pys:
                cands = p["candidates"]
                cond = {w: round(cscores[w], 5) for w in cands}
                uni = {w: round(ll_uni[w], 5) for w in cands}
                rec = {
                    "source": "expanded",
                    "context": ctx,
                    "pinyin": p["pinyin"],
                    "candidates": cands,
                    "ctxFreq": cfreq,
                    "condLL": cond,
                    "uniLL": uni,
                }
                f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
                written += 1

    print(f"Done! Wrote {written} expanded groups to {args.output} in {time.perf_counter() - t0:.1f}s", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
