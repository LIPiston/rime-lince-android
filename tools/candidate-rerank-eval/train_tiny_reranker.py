#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Train a tiny non-LLM Transformer Cross-Encoder neural reranker via listwise distillation.

Strictly zero test/val leakage:
- Trains ONLY on AISHELL-1 dev, KdConv train, CrossWOZ train (observed_scores.jsonl +
  sampled high-signal expanded_scores.jsonl from offline Qwen2.5-1.5B teacher).
- Validates & selects best checkpoint strictly on untouched internal train-tune (3,000 groups).
- Evaluates final frozen checkpoint on the 900 real GM1901 Top-5 cases (standalone + hybrid after LCP1).
"""
from __future__ import annotations

import argparse
import json
import math
import random
import sys
import time
from pathlib import Path
from typing import Dict, List, Tuple

import torch
import torch.nn as nn
import torch.nn.functional as F
from transformers import AutoModel, AutoTokenizer, get_cosine_schedule_with_warmup

sys.path.insert(0, str(Path(__file__).resolve().parent))
from eval_lcp1_offline import rerank_top5
from export_lcp1 import decode_lcp1


class TinyCrossEncoderReranker(nn.Module):
    """Lightweight Transformer encoder + scalar scoring head on [CLS]."""

    def __init__(self, model_name: str, dropout: float = 0.1):
        super().__init__()
        self.encoder = AutoModel.from_pretrained(model_name, trust_remote_code=False)
        hidden = self.encoder.config.hidden_size
        self.dropout = nn.Dropout(dropout)
        self.head = nn.Linear(hidden, 1)

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor, token_type_ids: torch.Tensor | None = None) -> torch.Tensor:
        out = self.encoder(input_ids=input_ids, attention_mask=attention_mask, token_type_ids=token_type_ids)
        cls = out.last_hidden_state[:, 0, :]
        return self.head(self.dropout(cls)).squeeze(-1)


def load_training_groups(
    obs_path: Path,
    exp_path: Path | None,
    max_exp_groups: int = 80000,
    exp_min_margin: float = 2.0,
    seed: int = 42,
) -> List[dict]:
    groups = []
    with obs_path.open("r", encoding="utf-8") as f:
        for line in f:
            if not line.strip():
                continue
            r = json.loads(line)
            cands = r["candidates"]
            if len(cands) < 2:
                continue
            emp_map = r["empCounts"]
            emp_vals = [float(emp_map.get(w, 0)) for w in cands]
            if sum(emp_vals) <= 0:
                continue
            cond = [float(r["condLL"][w]) for w in cands]
            groups.append({
                "ctx": r["context"],
                "cands": cands,
                "emp": emp_vals,
                "cond": cond,
                "is_obs": True,
            })

    if exp_path and exp_path.exists() and max_exp_groups > 0:
        exp_pool = []
        with exp_path.open("r", encoding="utf-8") as f:
            for line in f:
                if not line.strip():
                    continue
                r = json.loads(line)
                cands = r["candidates"]
                if len(cands) < 2:
                    continue
                cond = [float(r["condLL"][w]) for w in cands]
                s_sorted = sorted(cond, reverse=True)
                if (s_sorted[0] - s_sorted[1]) < exp_min_margin:
                    continue
                exp_pool.append({
                    "ctx": r["context"],
                    "cands": cands,
                    "emp": None,
                    "cond": cond,
                    "is_obs": False,
                })
        rng = random.Random(seed)
        if len(exp_pool) > max_exp_groups:
            exp_pool = rng.sample(exp_pool, max_exp_groups)
        groups.extend(exp_pool)
        print(f"  loaded obs={len(groups) - len(exp_pool)}, exp={len(exp_pool)}, total={len(groups)}", flush=True)
    else:
        print(f"  loaded obs={len(groups)}, exp=0", flush=True)
    return groups


def encode_group_pairs(tok, ctx: str, cands: List[str], cls_id: int, sep_id: int, max_len: int = 24):
    cids = tok.encode(ctx, add_special_tokens=False)
    # Keep trailing context chars if long
    if len(cids) > max_len - 8:
        cids = cids[-(max_len - 8) :]
    pairs = []
    segs = []
    for w in cids_or_none(cands):
        wids = tok.encode(w, add_special_tokens=False)
        if len(wids) > 6:
            wids = wids[:6]
        seq = [cls_id] + cids + [sep_id] + wids + [sep_id]
        seg = [0] * (len(cids) + 2) + [1] * (len(wids) + 1)
        pairs.append(seq)
        segs.append(seg)
    return pairs, segs


def cids_or_none(cands: List[str]) -> List[str]:
    return cands


@torch.inference_mode()
def score_eval_groups(model, tok, items: List[Tuple[str, List[str]]], batch_size: int = 1024, device: str = "cuda") -> List[List[float]]:
    model.eval()
    cls_id, sep_id, pad_id = tok.cls_token_id, tok.sep_token_id, tok.pad_token_id or 0
    # Flatten all unique (ctx, cand) pairs!
    unique_pairs = sorted({(ctx, w) for ctx, cands in items for w in cands})
    pair_scores: Dict[Tuple[str, str], float] = {}
    for start in range(0, len(unique_pairs), batch_size):
        chunk = unique_pairs[start : start + batch_size]
        seqs, segs = [], []
        for ctx, w in chunk:
            cids = tok.encode(ctx, add_special_tokens=False)[-16:]
            wids = tok.encode(w, add_special_tokens=False)[:6]
            seqs.append([cls_id] + cids + [sep_id] + wids + [sep_id])
            segs.append([0] * (len(cids) + 2) + [1] * (len(wids) + 1))
        ml = max(len(s) for s in seqs)
        inp = torch.full((len(chunk), ml), pad_id, dtype=torch.long, device=device)
        msk = torch.zeros((len(chunk), ml), dtype=torch.long, device=device)
        tt = torch.zeros((len(chunk), ml), dtype=torch.long, device=device)
        for r, (s, sg) in enumerate(zip(seqs, segs)):
            L = len(s)
            inp[r, :L] = torch.tensor(s, dtype=torch.long, device=device)
            msk[r, :L] = 1
            tt[r, :L] = torch.tensor(sg, dtype=torch.long, device=device)
        with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=("cuda" in device)):
            sc = model(inp, msk, tt).float().cpu().tolist()
        for pair, val in zip(chunk, sc):
            pair_scores[pair] = float(val)
    return [[pair_scores[(ctx, w)] for w in cands] for ctx, cands in items]


def eval_tune(model, tok, tune_data: List[dict], device: str = "cuda") -> Tuple[float, int, int]:
    items = [(g["context"], g["candidates"]) for g in tune_data]
    all_sc = score_eval_groups(model, tok, items, device=device)
    ok = wins = losses = 0
    for g, sc in zip(tune_data, all_sc):
        cands, tgt = g["candidates"], g["target"]
        bi = max(range(len(cands)), key=lambda i: sc[i])
        b_ok = cands[0] == tgt
        n_ok = cands[bi] == tgt
        ok += int(n_ok)
        if n_ok and not b_ok:
            wins += 1
        elif not n_ok and b_ok:
            losses += 1
    return ok / len(tune_data), ok, len(tune_data)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", required=True)
    parser.add_argument("--distill-dir", type=Path, default=Path("build/candidate-rerank/neural-distill"))
    parser.add_argument("--obs-scores", type=Path, default=Path("build/candidate-rerank/neural-distill/qwen15b-base-period/observed_scores.jsonl"))
    parser.add_argument("--exp-scores", type=Path, default=Path("build/candidate-rerank/neural-distill/qwen15b-base-period/expanded_scores.jsonl"))
    parser.add_argument("--max-exp-groups", type=int, default=120000)
    parser.add_argument("--exp-min-margin", type=float, default=2.0)
    parser.add_argument("--epochs", type=int, default=3)
    parser.add_argument("--batch-groups", type=int, default=128)
    parser.add_argument("--lr", type=float, default=1e-4)
    parser.add_argument("--kd-temp", type=float, default=1.5)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--seed", type=int, default=42)
    args = parser.parse_args()

    random.seed(args.seed)
    torch.manual_seed(args.seed)
    device = "cuda" if torch.cuda.is_available() else "cpu"
    args.output_dir.mkdir(parents=True, exist_ok=True)

    print(f"\n=== Training {args.model} ===", flush=True)
    tok = AutoTokenizer.from_pretrained(args.model, trust_remote_code=False)
    model = TinyCrossEncoderReranker(args.model).to(device)
    n_params = sum(p.numel() for p in model.parameters())
    print(f"  params={n_params/1e6:.2f}M (est INT8 ~{n_params/1e6:.1f} MB)", flush=True)

    cls_id, sep_id, pad_id = tok.cls_token_id, tok.sep_token_id, tok.pad_token_id or 0
    # Pre-tokenize cache for blazing speed
    print("Loading training groups...", flush=True)
    groups = load_training_groups(args.obs_scores, args.exp_scores, args.max_exp_groups, args.exp_min_margin, args.seed)
    tune_data = [
        json.loads(l) for l in (args.distill_dir / "tune_eval.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()
    ]

    # Pre-encode strings to token IDs once
    print("Pre-tokenizing unique strings...", flush=True)
    t_tok = time.perf_counter()
    tok_cache: Dict[str, List[int]] = {}
    for g in groups:
        c = g["ctx"]
        if c not in tok_cache:
            tok_cache[c] = tok.encode(c, add_special_tokens=False)[-16:]
        for w in g["cands"]:
            if w not in tok_cache:
                tok_cache[w] = tok.encode(w, add_special_tokens=False)[:6]
    print(f"  cached {len(tok_cache)} strings in {time.perf_counter() - t_tok:.1f}s", flush=True)

    total_steps = math.ceil(len(groups) / args.batch_groups) * args.epochs
    optimizer = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    scheduler = get_cosine_schedule_with_warmup(optimizer, num_warmup_steps=max(50, total_steps // 10), num_training_steps=total_steps)

    best_acc = -1.0
    best_path = args.output_dir / "best.pt"
    rng = random.Random(args.seed)
    T = args.kd_temp

    for epoch in range(1, args.epochs + 1):
        model.train()
        rng.shuffle(groups)
        t0 = time.perf_counter()
        running_loss = 0.0
        n_steps = 0

        for start in range(0, len(groups), args.batch_groups):
            batch = groups[start : start + args.batch_groups]
            seqs, segs, spans = [], [], []
            for g in batch:
                cids = tok_cache[g["ctx"]]
                s_idx = len(seqs)
                for w in g["cands"]:
                    wids = tok_cache[w]
                    seqs.append([cls_id] + cids + [sep_id] + wids + [sep_id])
                    segs.append([0] * (len(cids) + 2) + [1] * (len(wids) + 1))
                spans.append((s_idx, len(seqs)))

            ml = max(len(s) for s in seqs)
            bsz = len(seqs)
            inp = torch.full((bsz, ml), pad_id, dtype=torch.long)
            msk = torch.zeros((bsz, ml), dtype=torch.long)
            tt = torch.zeros((bsz, ml), dtype=torch.long)
            for r, (s, sg) in enumerate(zip(seqs, segs)):
                L = len(s)
                inp[r, :L] = torch.tensor(s, dtype=torch.long)
                msk[r, :L] = 1
                tt[r, :L] = torch.tensor(sg, dtype=torch.long)

            # Vectorized tensor prep on CPU -> single H2D copy per batch!
            Kmax = max(len(g["cands"]) for g in batch)
            bg = len(batch)
            cond_mat = torch.full((bg, Kmax), -1e9, dtype=torch.float32)
            emp_mat = torch.zeros((bg, Kmax), dtype=torch.float32)
            obs_mask = torch.zeros(bg, dtype=torch.bool)
            cand_mask = torch.zeros((bg, Kmax), dtype=torch.bool)
            g_indices = torch.zeros((bg, Kmax), dtype=torch.long)
            for bi, (g, (s_idx, e_idx)) in enumerate(zip(batch, spans)):
                k = e_idx - s_idx
                cond_mat[bi, :k] = torch.tensor(g["cond"], dtype=torch.float32)
                cand_mask[bi, :k] = True
                g_indices[bi, :k] = torch.arange(s_idx, e_idx)
                if g["is_obs"]:
                    obs_mask[bi] = True
                    ev = torch.tensor(g["emp"], dtype=torch.float32)
                    emp_mat[bi, :k] = ev / ev.sum()

            inp = inp.to(device, non_blocking=True)
            msk = msk.to(device, non_blocking=True)
            tt = tt.to(device, non_blocking=True)
            cond_mat = cond_mat.to(device, non_blocking=True)
            emp_mat = emp_mat.to(device, non_blocking=True)
            obs_mask = obs_mask.to(device, non_blocking=True)
            cand_mask = cand_mask.to(device, non_blocking=True)
            g_indices = g_indices.to(device, non_blocking=True)

            optimizer.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.bfloat16, enabled=("cuda" in device)):
                flat_logits = model(inp, msk, tt).float()

            z = flat_logits[g_indices].masked_fill(~cand_mask, -1e9)  # [bg, Kmax]
            p_t = F.softmax(cond_mat / T, dim=1)
            log_p_s_T = F.log_softmax(z / T, dim=1)
            loss_kd = -(p_t * log_p_s_T).masked_fill(~cand_mask, 0.0).sum(dim=1) * (T * T)
            # Subtract teacher entropy so loss_kd == KL(p_t || p_s) >= 0
            ent_t = -(p_t * torch.log(p_t.clamp_min(1e-12))).masked_fill(~cand_mask, 0.0).sum(dim=1) * (T * T)
            loss_kd = (loss_kd - ent_t).clamp_min(0.0)
            log_p_s = F.log_softmax(z, dim=1)
            loss_emp = -(emp_mat * log_p_s).masked_fill(~cand_mask, 0.0).sum(dim=1)
            per_g = torch.where(obs_mask, 0.6 * loss_emp + 0.4 * loss_kd, 0.5 * loss_kd)
            loss = per_g.mean()
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            scheduler.step()

            running_loss += float(loss.item())
            n_steps += 1
            if n_steps % 500 == 0:
                print(f"  ep {epoch} step {n_steps} loss={running_loss/n_steps:.4f} ({time.perf_counter()-t0:.1f}s)", flush=True)

        tune_acc, tune_ok, tune_n = eval_tune(model, tok, tune_data, device)
        print(
            f"  [Epoch {epoch}/{args.epochs}] loss={running_loss/n_steps:.4f} time={time.perf_counter()-t0:.1f}s "
            f"| tune_eval Top-1: {tune_ok}/{tune_n} ({100*tune_acc:.2f}%)",
            flush=True,
        )
        if tune_acc > best_acc:
            best_acc = tune_acc
            torch.save(model.state_dict(), best_path)

    # Load best checkpoint & evaluate on the 900 real GM1901 Top-5 cases!
    model.load_state_dict(torch.load(best_path, map_location=device, weights_only=True))
    model.eval()
    print(f"\n--- Final Evaluation of best checkpoint (tune={100*best_acc:.2f}%) on 900 GM1901 cases ---", flush=True)

    REPORTS = {
        "aishell": Path("build/candidate-rerank/a2-multidomain-aishell/report.json"),
        "colloquial_test": Path("build/candidate-rerank/a2-multidomain-colloquial/report.json"),
        "colloquial_val": Path("build/candidate-rerank/a2-val-length-guard/report.json"),
    }
    NEW_MIN, NEW_TBL = decode_lcp1(Path("app/src/main/assets/candidate-rerank/lince-context-pairs.bin").read_bytes())
    all_cases = [(name, c) for name, p in REPORTS.items() for c in json.loads(p.read_text())["cases"]]
    eval_items = []
    for name, c in all_cases:
        top5 = c["baseTop5"]
        tlen = len(top5[0]["text"])
        elig = [x["text"] for x in top5 if len(x["text"]) == tlen]
        eval_items.append((c["context"], elig))
    all_sc = score_eval_groups(model, tok, eval_items, device=device)

    summary = {"model": args.model, "paramsM": round(n_params / 1e6, 2), "bestTuneAcc": round(best_acc, 4), "standalone": {}, "hybridAfterLCP1": {}}
    for mode in ("standalone", "hybridAfterLCP1"):
        print(f"  [{mode}]")
        for m in (0.0, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0):
            ok = gain = loss = 0
            per = {}
            for (name, c), (_, elig), sc in zip(all_cases, eval_items, all_sc):
                l_pred, l_app, _ = rerank_top5(c["context"], c["baseTop5"], NEW_TBL, NEW_MIN)
                if mode == "hybridAfterLCP1" and l_app:
                    pred = l_pred
                elif len(elig) >= 2:
                    bi = max(range(len(elig)), key=lambda i: sc[i])
                    pred = elig[bi] if (sc[bi] - sc[0]) >= m else c["baseTop5"][0]["text"]
                else:
                    pred = c["baseTop5"][0]["text"]
                ref_ok = (l_pred == c["target"]) if mode == "hybridAfterLCP1" else (c["baseTop1"] == c["target"])
                n_ok = pred == c["target"]
                ok += int(n_ok)
                if n_ok and not ref_ok:
                    gain += 1
                if not n_ok and ref_ok:
                    loss += 1
                per[name] = per.get(name, 0) + int(n_ok)
            summary[mode][str(m)] = {"ok": ok, "gain": gain, "loss": loss, "net": gain - loss, "per": per}
            tag = "vs LCP1" if mode == "hybridAfterLCP1" else "vs Base"
            print(f"    m>={m:.1f}: {ok}/900 ({100*ok/900:5.2f}%) {tag} +{gain:3d}/-{loss:2d} (net {gain-loss:+3d}) | A={per['aishell']} C={per['colloquial_test']} V={per['colloquial_val']}", flush=True)

    # Save tokenizer artifacts alongside best.pt for offline teacher scoring and distillation.
    tok.save_pretrained(args.output_dir / "tokenizer")
    # Save exact resolved model metadata (no desktop CPU benchmark per mobile-only testing focus).
    summary["maxExpGroups"] = args.max_exp_groups
    summary["epochs"] = args.epochs
    summary["lr"] = args.lr
    summary["kdTemp"] = args.kd_temp
    (args.output_dir / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
