#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Score candidate homophone groups with an offline causal LM teacher (exact log-likelihood).

Runs offline on desktop GPU (no Android runtime library, no user logs, no test sentences).
Uses exact causal log-probability sum log P(prefix + ctx + cand) so BPE boundary merges
between context and candidate remain mathematically exact, and avoids all prompt/position bias.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import time
from pathlib import Path
from typing import Dict, List, Sequence, Tuple

import torch
import torch.nn.functional as F
from transformers import AutoModelForCausalLM, AutoTokenizer


def score_strings_exact(
    model,
    tokenizer,
    texts: Sequence[str],
    prefix_ids: List[int],
    batch_size: int = 256,
    device: str = "cuda",
) -> Dict[str, float]:
    """Return exact log P(text | prefix) summed over all tokens of text."""
    unique_texts = sorted(set(texts))
    if not unique_texts:
        return {}

    # Tokenize once without special tokens; prepend prefix_ids explicitly.
    encoded: List[Tuple[str, List[int]]] = []
    for t in unique_texts:
        ids = tokenizer.encode(t, add_special_tokens=False)
        encoded.append((t, prefix_ids + ids))

    # Sort by length to minimize padding overhead.
    encoded.sort(key=lambda item: len(item[1]))
    pad_id = tokenizer.pad_token_id if tokenizer.pad_token_id is not None else tokenizer.eos_token_id
    prefix_len = len(prefix_ids)
    results: Dict[str, float] = {}

    t0 = time.perf_counter()
    total_tokens = 0
    with torch.inference_mode():
        for start in range(0, len(encoded), batch_size):
            batch = encoded[start : start + batch_size]
            max_len = max(len(ids) for _, ids in batch)
            bsz = len(batch)
            input_ids = torch.full((bsz, max_len), pad_id, dtype=torch.long)
            attn_mask = torch.zeros((bsz, max_len), dtype=torch.long)
            for row, (_, ids) in enumerate(batch):
                L = len(ids)
                input_ids[row, :L] = torch.tensor(ids, dtype=torch.long)
                attn_mask[row, :L] = 1
                total_tokens += L

            input_ids = input_ids.to(device, non_blocking=True)
            attn_mask = attn_mask.to(device, non_blocking=True)

            outputs = model(input_ids=input_ids, attention_mask=attn_mask, use_cache=False)
            logits = outputs.logits  # [B, T, V]
            # Shift: logits[t] predicts input_ids[t + 1]
            # Use fused cross_entropy directly on bf16 logits (internally accumulates in fp32)
            # to avoid materializing a huge [B, T, V] fp32 tensor.
            shift_logits = logits[:, :-1, :]
            shift_targets = input_ids[:, 1:]
            nll = F.cross_entropy(
                shift_logits.reshape(-1, shift_logits.size(-1)),
                shift_targets.reshape(-1),
                reduction="none",
            ).float().reshape(bsz, -1)

            # Sum log-probs only for tokens AFTER prefix_ids (i.e. indices >= prefix_len - 1 in shifted view)
            # If prefix_len == 0, sum over all shifted positions (t_1..t_{L-1}).
            score_start = max(0, prefix_len - 1)
            mask = attn_mask[:, 1:].float()
            if score_start > 0:
                mask[:, :score_start] = 0.0
            seq_ll = (-(nll * mask).sum(dim=1)).cpu().tolist()
            for (txt, _), ll in zip(batch, seq_ll):
                results[txt] = float(ll)

            if (start // batch_size) % 25 == 0 and start > 0:
                elapsed = time.perf_counter() - t0
                rate = start / elapsed if elapsed > 0 else 0.0
                print(f"    scored {start}/{len(encoded)} ({rate:.0f} strs/s, {elapsed:.1f}s)", flush=True)

    elapsed = time.perf_counter() - t0
    rate = len(encoded) / elapsed if elapsed > 0 else 0.0
    print(f"  done: {len(encoded)} unique strings ({total_tokens} tokens) in {elapsed:.2f}s ({rate:.0f} strs/s)", flush=True)
    return results


def resolve_prefix_ids(tokenizer, prefix_mode: str) -> List[int]:
    if prefix_mode == "endoftext":
        return tokenizer.encode("<|endoftext|>", add_special_tokens=False)
    if prefix_mode == "eos":
        return [tokenizer.eos_token_id]
    if prefix_mode == "period":
        return tokenizer.encode("。", add_special_tokens=False)
    if prefix_mode == "newline":
        return tokenizer.encode("\n", add_special_tokens=False)
    if prefix_mode == "bos_or_eos":
        tok = tokenizer.bos_token_id if tokenizer.bos_token_id is not None else tokenizer.eos_token_id
        return [tok]
    if prefix_mode == "none":
        return []
    return tokenizer.encode(prefix_mode, add_special_tokens=False)


def evaluate_tune_groups(
    tune_groups: Sequence[dict],
    ll_joint: Dict[str, float],
    ll_ctx: Dict[str, float],
    ll_uni: Dict[str, float],
) -> dict:
    """Evaluate teacher log-likelihood ranking on internal train-tune homophone groups."""
    out = {}
    for alpha in (0.0, 0.25, 0.5, 0.75, 1.0):
        top1_ok = 0
        total = 0
        margin_stats = []
        for g in tune_groups:
            ctx = g["context"]
            tgt = g["target"]
            cands = g["candidates"]
            base_c = ll_ctx[ctx]
            scores = {}
            for w in cands:
                s = (ll_joint[ctx + w] - base_c) - alpha * ll_uni[w]
                scores[w] = s
            ranked = sorted(cands, key=lambda w: (-scores[w], cands.index(w)))
            total += 1
            if ranked[0] == tgt:
                top1_ok += 1
            best_other = max(scores[w] for w in cands if w != ranked[0])
            margin_stats.append((scores[ranked[0]] - best_other, ranked[0] == tgt, ranked[0] == cands[0]))

        # Precision/recall of flipping away from dict-top1 at various margins
        flips = {}
        for tau in (0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0):
            wins = 0
            losses = 0
            for g, (margin, pred_ok, pred_is_base) in zip(tune_groups, margin_stats):
                if margin < tau or pred_is_base:
                    continue
                base_ok = g["candidates"][0] == g["target"]
                if pred_ok and not base_ok:
                    wins += 1
                elif not pred_ok and base_ok:
                    losses += 1
            flips[str(tau)] = {
                "wins": wins,
                "losses": losses,
                "net": wins - losses,
                "precision": round(wins / (wins + losses), 4) if (wins + losses) else None,
            }
        out[f"alpha={alpha}"] = {
            "total": total,
            "top1": top1_ok,
            "acc": round(top1_ok / total, 4) if total else 0.0,
            "flipsFromDictTop1": flips,
        }
    return out


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", default="Qwen/Qwen2.5-0.5B-Instruct")
    parser.add_argument("--revision", default=None)
    parser.add_argument("--prefix-mode", default="endoftext", choices=("endoftext", "eos", "period", "newline", "bos_or_eos", "none"))
    parser.add_argument("--distill-dir", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--batch-size", type=int, default=256)
    parser.add_argument("--device", default="cuda")
    parser.add_argument("--mode", choices=("tune", "observed", "expanded", "all"), default="all")
    parser.add_argument("--max-observed-groups", type=int, default=0, help="0 = all")
    parser.add_argument("--max-expanded-contexts", type=int, default=600)
    parser.add_argument("--max-expanded-pinyins", type=int, default=300)
    parser.add_argument("--only-emp-ge1", action="store_true")
    parser.add_argument("--resume", action="store_true", help="Reuse cached string log-probs if present")
    args = parser.parse_args()

    out_dir = args.output_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    print(f"Loading model {args.model} ({args.device}, bf16)...", flush=True)
    t_load = time.perf_counter()
    tokenizer = AutoTokenizer.from_pretrained(args.model, revision=args.revision, trust_remote_code=False)
    model = AutoModelForCausalLM.from_pretrained(
        args.model,
        revision=args.revision,
        dtype=torch.bfloat16,
        trust_remote_code=False,
    ).to(args.device)
    model.eval()
    resolved_rev = getattr(model.config, "_commit_hash", None) or args.revision or "unknown"
    prefix_ids = resolve_prefix_ids(tokenizer, args.prefix_mode)
    print(f"  loaded in {time.perf_counter() - t_load:.2f}s, rev={resolved_rev}, prefix_ids={prefix_ids}", flush=True)

    # Save model metadata
    meta = {
        "model": args.model,
        "resolvedRevision": resolved_rev,
        "prefixMode": args.prefix_mode,
        "prefixIds": prefix_ids,
        "dtype": "bfloat16",
        "device": args.device,
        "gpuName": torch.cuda.get_device_name(0) if torch.cuda.is_available() and "cuda" in args.device else None,
        "licenseNote": "Verify exact model card license before distribution (Qwen2.5-0.5B-Instruct is Apache-2.0).",
        "acceptanceLeakage": False,
    }
    (out_dir / "teacher_meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    # 1. Tune eval
    if args.mode in ("tune", "all"):
        print("\n=== Scoring internal train-tune set ===", flush=True)
        tune_groups = [
            json.loads(line)
            for line in (args.distill_dir / "tune_eval.jsonl").read_text(encoding="utf-8").splitlines()
            if line.strip()
        ]
        joint_strs = [g["context"] + w for g in tune_groups for w in g["candidates"]]
        ctx_strs = [g["context"] for g in tune_groups]
        uni_strs = [w for g in tune_groups for w in g["candidates"]]
        ll_joint = score_strings_exact(model, tokenizer, joint_strs, prefix_ids, args.batch_size, args.device)
        ll_ctx = score_strings_exact(model, tokenizer, ctx_strs, prefix_ids, args.batch_size, args.device)
        ll_uni = score_strings_exact(model, tokenizer, uni_strs, prefix_ids, args.batch_size, args.device)
        report = evaluate_tune_groups(tune_groups, ll_joint, ll_ctx, ll_uni)
        base_ok = sum(1 for g in tune_groups if g["candidates"][0] == g["target"])
        full_report = {
            "prefixMode": args.prefix_mode,
            "model": args.model,
            "resolvedRevision": resolved_rev,
            "dictTop1": base_ok,
            "total": len(tune_groups),
            "dictTop1Acc": round(base_ok / len(tune_groups), 4) if tune_groups else 0.0,
            "results": report,
        }
        (out_dir / f"tune_report_{args.prefix_mode}.json").write_text(
            json.dumps(full_report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
        print(f"Dict-weight Top-1 baseline on train-tune: {base_ok}/{len(tune_groups)} ({full_report['dictTop1Acc']:.4f})")
        for k, v in report.items():
            f15 = v["flipsFromDictTop1"]["1.5"]
            f20 = v["flipsFromDictTop1"]["2.0"]
            print(f"  {k}: top1={v['top1']}/{v['total']} ({v['acc']:.4f}) | tau=1.5: +{f15['wins']}/-{f15['losses']} | tau=2.0: +{f20['wins']}/-{f20['losses']}")

    # 2. Observed groups (count>=2 and count==1 from train-fit)
    if args.mode in ("observed", "all"):
        print("\n=== Scoring observed train-fit homophone groups ===", flush=True)
        obs_path = args.distill_dir / "emp_groups.jsonl"
        obs_groups = [json.loads(l) for l in obs_path.read_text(encoding="utf-8").splitlines() if l.strip()]
        # Sort so maxEmp>=2 and higher context frequency come first if capped
        obs_groups.sort(key=lambda g: (-min(g["maxEmpCount"], 5), -g["ctxFreq"], g["context"], g["pinyin"]))
        if args.max_observed_groups > 0:
            obs_groups = obs_groups[: args.max_observed_groups]

        out_obs = out_dir / "observed_scores.jsonl"
        joint_strs = [g["context"] + w for g in obs_groups for w in g["candidates"]]
        ctx_strs = [g["context"] for g in obs_groups]
        uni_strs = [w for g in obs_groups for w in g["candidates"]]
        print(f"  groups={len(obs_groups)}, unique_joint={len(set(joint_strs))}, unique_ctx={len(set(ctx_strs))}, unique_uni={len(set(uni_strs))}", flush=True)
        ll_joint = score_strings_exact(model, tokenizer, joint_strs, prefix_ids, args.batch_size, args.device)
        ll_ctx = score_strings_exact(model, tokenizer, ctx_strs, prefix_ids, args.batch_size, args.device)
        ll_uni = score_strings_exact(model, tokenizer, uni_strs, prefix_ids, args.batch_size, args.device)

        with out_obs.open("w", encoding="utf-8") as f:
            for g in obs_groups:
                ctx = g["context"]
                base_c = ll_ctx[ctx]
                cond = {w: round(ll_joint[ctx + w] - base_c, 5) for w in g["candidates"]}
                uni = {w: round(ll_uni[w], 5) for w in g["candidates"]}
                rec = {
                    "source": "observed",
                    "context": ctx,
                    "pinyin": g["pinyin"],
                    "candidates": g["candidates"],
                    "empCounts": g["empCounts"],
                    "ctxFreq": g["ctxFreq"],
                    "condLL": cond,
                    "uniLL": uni,
                }
                f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
        print(f"  wrote {out_obs}", flush=True)

    # 3. Expanded grid: frequent train-fit contexts × top confusable homophone pinyins
    if args.mode in ("expanded", "all"):
        print("\n=== Scoring expanded (top_contexts x top_confusable_pinyins) ===", flush=True)
        top_ctxs = json.loads((args.distill_dir / "top_contexts.json").read_text(encoding="utf-8"))[: args.max_expanded_contexts]
        top_pys = json.loads((args.distill_dir / "top_confusable_pinyins.json").read_text(encoding="utf-8"))[: args.max_expanded_pinyins]

        # Skip pairs already scored in observed_scores.jsonl
        already = set()
        obs_scores_file = out_dir / "observed_scores.jsonl"
        if obs_scores_file.exists():
            with obs_scores_file.open("r", encoding="utf-8") as f:
                for line in f:
                    if not line.strip():
                        continue
                    r = json.loads(line)
                    already.add((r["context"], r["pinyin"], len(r["candidates"][0])))

        exp_groups = []
        for ci in top_ctxs:
            ctx = ci["context"]
            for pi in top_pys:
                key = (ctx, pi["pinyin"], pi["len"])
                if key in already:
                    continue
                exp_groups.append({
                    "context": ctx,
                    "ctxFreq": ci["freq"],
                    "pinyin": pi["pinyin"],
                    "candidates": pi["candidates"],
                })
        print(f"  expanded_groups={len(exp_groups)} ({len(top_ctxs)} ctx x {len(top_pys)} py minus observed)", flush=True)

        joint_strs = [g["context"] + w for g in exp_groups for w in g["candidates"]]
        ctx_strs = [g["context"] for g in exp_groups]
        uni_strs = [w for g in exp_groups for w in g["candidates"]]
        print(f"  unique_joint={len(set(joint_strs))}, unique_ctx={len(set(ctx_strs))}, unique_uni={len(set(uni_strs))}", flush=True)

        ll_joint = score_strings_exact(model, tokenizer, joint_strs, prefix_ids, args.batch_size, args.device)
        ll_ctx = score_strings_exact(model, tokenizer, ctx_strs, prefix_ids, args.batch_size, args.device)
        ll_uni = score_strings_exact(model, tokenizer, uni_strs, prefix_ids, args.batch_size, args.device)

        out_exp = out_dir / "expanded_scores.jsonl"
        with out_exp.open("w", encoding="utf-8") as f:
            for g in exp_groups:
                ctx = g["context"]
                base_c = ll_ctx[ctx]
                cond = {w: round(ll_joint[ctx + w] - base_c, 5) for w in g["candidates"]}
                uni = {w: round(ll_uni[w], 5) for w in g["candidates"]}
                rec = {
                    "source": "expanded",
                    "context": ctx,
                    "pinyin": g["pinyin"],
                    "candidates": g["candidates"],
                    "ctxFreq": g["ctxFreq"],
                    "condLL": cond,
                    "uniLL": uni,
                }
                f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")
        print(f"  wrote {out_exp}", flush=True)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
