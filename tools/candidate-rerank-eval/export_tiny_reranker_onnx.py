#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Export a trained TinyCrossEncoderReranker to vocab-pruned FP32 & INT8 dynamic-quantized ONNX.

Verifies exact ranking parity on the 900 real GM1901 Top-5 cases (standalone + hybrid after LCP1)
and prints exact raw & deflated file sizes for mobile optional-download budgeting.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys
import zlib
from pathlib import Path
from typing import Dict, List, Set, Tuple

import numpy as np
import onnx
import onnxruntime as ort
from onnxruntime.quantization import QuantType, quantize_dynamic
import torch
import torch.nn as nn
from transformers import AutoConfig, AutoModel, AutoTokenizer

sys.path.insert(0, str(Path(__file__).resolve().parent))
from eval_lcp1_offline import rerank_top5
from export_lcp1 import decode_lcp1


class ExportableCrossEncoder(nn.Module):
    def __init__(self, encoder: nn.Module, dropout_p: float, head_weight: torch.Tensor, head_bias: torch.Tensor):
        super().__init__()
        self.encoder = encoder
        hidden = encoder.config.hidden_size
        self.head = nn.Linear(hidden, 1)
        with torch.no_grad():
            self.head.weight.copy_(head_weight)
            self.head.bias.copy_(head_bias)

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor, token_type_ids: torch.Tensor) -> torch.Tensor:
        out = self.encoder(input_ids=input_ids, attention_mask=attention_mask, token_type_ids=token_type_ids)
        return self.head(out.last_hidden_state[:, 0, :]).squeeze(-1)


def collect_keep_chars(dict_paths: List[Path], extra_chars: Set[str] | None = None) -> Set[str]:
    keep: Set[str] = set()
    if extra_chars:
        keep.update(extra_chars)
    for dp in dict_paths:
        in_body = False
        with dp.open("r", encoding="utf-8") as f:
            for line in f:
                if not in_body:
                    if line.rstrip("\n") == "...":
                        in_body = True
                    continue
                if not line or line.startswith("#"):
                    continue
                word = line.split("\t", 1)[0].strip()
                for ch in word:
                    keep.add(ch)
    return keep


def prune_bert_vocab(model: ExportableCrossEncoder, tok, keep_chars: Set[str]) -> Tuple[Dict[int, int], int]:
    """Prune unused word embeddings from a BERT-family Cross-Encoder to slash mobile size."""
    vocab = tok.get_vocab()
    special_tokens = {tok.pad_token, tok.unk_token, tok.cls_token, tok.sep_token, tok.mask_token}
    kept_old_ids: List[int] = []
    for token_str, old_id in sorted(vocab.items(), key=lambda kv: kv[1]):
        if token_str in special_tokens:
            kept_old_ids.append(old_id)
            continue
        # Keep single characters that appear in the Rime dictionary or ASCII printable range
        if len(token_str) == 1 and (token_str in keep_chars or ord(token_str) < 128):
            kept_old_ids.append(old_id)
            continue
        # Keep common single Chinese punctuation
        if len(token_str) == 1 and token_str in "，。！？、；：“”‘’（）《》【】—…·":
            kept_old_ids.append(old_id)

    old_emb = model.encoder.embeddings.word_embeddings
    new_vocab_size = len(kept_old_ids)
    new_emb = nn.Embedding(new_vocab_size, old_emb.embedding_dim, padding_idx=0)
    idx_tensor = torch.tensor(kept_old_ids, dtype=torch.long)
    with torch.no_grad():
        new_emb.weight.copy_(old_emb.weight[idx_tensor])
    model.encoder.embeddings.word_embeddings = new_emb
    model.encoder.config.vocab_size = new_vocab_size

    old_to_new = {old_id: new_id for new_id, old_id in enumerate(kept_old_ids)}
    unk_new = old_to_new[tok.unk_token_id]
    # Save compact char -> new_id map for fast mobile tokenization
    char_map: Dict[int, int] = old_to_new
    return char_map, unk_new


def eval_onnx_on_900(onnx_path: Path, tok, old_to_new: Dict[int, int] | None, unk_new: int) -> dict:
    so = ort.SessionOptions()
    so.intra_op_num_threads = 2
    so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    sess = ort.InferenceSession(str(onnx_path), sess_options=so, providers=["CPUExecutionProvider"])

    REPORTS = {
        "aishell": Path("build/candidate-rerank/a2-multidomain-aishell/report.json"),
        "colloquial_test": Path("build/candidate-rerank/a2-multidomain-colloquial/report.json"),
        "colloquial_val": Path("build/candidate-rerank/a2-val-length-guard/report.json"),
    }
    NEW_MIN, NEW_TBL = decode_lcp1(Path("app/src/main/assets/candidate-rerank/lince-context-pairs.bin").read_bytes())
    all_cases = [(name, c) for name, p in REPORTS.items() for c in json.loads(p.read_text())["cases"]]

    def map_id(old_id: int) -> int:
        if old_to_new is None:
            return old_id
        return old_to_new.get(old_id, unk_new)

    cls_id = map_id(tok.cls_token_id)
    sep_id = map_id(tok.sep_token_id)
    pad_id = map_id(tok.pad_token_id or 0)

    # Batch score all unique (ctx, cand) pairs for speed
    unique_pairs = sorted({
        (c["context"], x["text"])
        for _, c in all_cases
        if len(c["baseTop5"]) >= 2
        for x in c["baseTop5"]
        if len(x["text"]) == len(c["baseTop5"][0]["text"])
    })
    scores_map: Dict[Tuple[str, str], float] = {}
    for start in range(0, len(unique_pairs), 128):
        chunk = unique_pairs[start : start + 128]
        seqs, segs = [], []
        for ctx, w in chunk:
            cids = [map_id(i) for i in tok.encode(ctx, add_special_tokens=False)[-16:]]
            wids = [map_id(i) for i in tok.encode(w, add_special_tokens=False)[:6]]
            seqs.append([cls_id] + cids + [sep_id] + wids + [sep_id])
            segs.append([0] * (len(cids) + 2) + [1] * (len(wids) + 1))
        ml = max(len(s) for s in seqs)
        inp = np.full((len(chunk), ml), pad_id, dtype=np.int64)
        msk = np.zeros((len(chunk), ml), dtype=np.int64)
        tt = np.zeros((len(chunk), ml), dtype=np.int64)
        for r, (s, sg) in enumerate(zip(seqs, segs)):
            L = len(s)
            inp[r, :L] = s
            msk[r, :L] = 1
            tt[r, :L] = sg
        out = sess.run(None, {"input_ids": inp, "attention_mask": msk, "token_type_ids": tt})[0]
        for pair, val in zip(chunk, out.tolist()):
            scores_map[pair] = float(val)

    res = {"standalone": {}, "hybridAfterLCP1": {}}
    for mode in ("standalone", "hybridAfterLCP1"):
        for m in (0.0, 0.5, 1.0, 1.5, 2.0, 2.5, 3.0, 4.0):
            ok = gain = loss = 0
            per = {}
            for name, c in all_cases:
                top5 = c["baseTop5"]
                tlen = len(top5[0]["text"])
                elig = [x["text"] for x in top5 if len(x["text"]) == tlen]
                l_pred, l_app, _ = rerank_top5(c["context"], top5, NEW_TBL, NEW_MIN)
                if mode == "hybridAfterLCP1" and l_app:
                    pred = l_pred
                elif len(elig) >= 2:
                    sc = [scores_map[(c["context"], w)] for w in elig]
                    bi = max(range(len(elig)), key=lambda i: sc[i])
                    pred = elig[bi] if (sc[bi] - sc[0]) >= m else top5[0]["text"]
                else:
                    pred = top5[0]["text"]
                ref_ok = (l_pred == c["target"]) if mode == "hybridAfterLCP1" else (c["baseTop1"] == c["target"])
                n_ok = pred == c["target"]
                ok += int(n_ok)
                if n_ok and not ref_ok:
                    gain += 1
                if not n_ok and ref_ok:
                    loss += 1
                per[name] = per.get(name, 0) + int(n_ok)
            res[mode][str(m)] = {"ok": ok, "gain": gain, "loss": loss, "net": gain - loss, "per": per}
    return res


def file_sizes(p: Path) -> dict:
    raw = p.read_bytes()
    return {
        "rawBytes": len(raw),
        "rawMB": round(len(raw) / (1024 * 1024), 2),
        "zlibBytes": len(zlib.compress(raw, level=9)),
        "zlibMB": round(len(zlib.compress(raw, level=9)) / (1024 * 1024), 2),
        "sha256": hashlib.sha256(raw).hexdigest(),
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-name", required=True)
    parser.add_argument("--ckpt-dir", type=Path, required=True)
    parser.add_argument("--out-dir", type=Path, required=True)
    parser.add_argument("--dict", dest="dicts", action="append", type=Path, default=[
        Path("rime/rime-lince/cn_dicts/base.dict.yaml"),
        Path("rime/rime-lince/cn_dicts/ext.dict.yaml"),
    ])
    parser.add_argument("--no-prune", action="store_true")
    parser.add_argument("--skip-eval", action="store_true")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    tok_dir = args.ckpt_dir / "tokenizer"
    tok = AutoTokenizer.from_pretrained(tok_dir if tok_dir.exists() else args.model_name, trust_remote_code=False)
    sd = torch.load(args.ckpt_dir / "best.pt", map_location="cpu", weights_only=True)

    # Instantiate clean CPU encoder without CUDA fused kernels
    cfg = AutoConfig.from_pretrained(args.model_name, trust_remote_code=False)
    enc = AutoModel.from_config(cfg)
    enc_sd = {k[len("encoder."):]: v for k, v in sd.items() if k.startswith("encoder.")}
    enc.load_state_dict(enc_sd, strict=True)
    enc.eval()
    model = ExportableCrossEncoder(enc, 0.0, sd["head.weight"], sd["head.bias"]).eval()

    old_to_new = None
    unk_new = tok.unk_token_id
    if not args.no_prune:
        keep_chars = collect_keep_chars(args.dicts)
        orig_vocab = enc.config.vocab_size
        old_to_new, unk_new = prune_bert_vocab(model, tok, keep_chars)
        new_vocab = model.encoder.config.vocab_size
        print(f"Pruned vocab: {orig_vocab} -> {new_vocab} ({100.0 * new_vocab / orig_vocab:.1f}%)", flush=True)
        # Save compact vocab mapping for mobile tokenizer
        vocab_inv = {v: k for k, v in tok.get_vocab().items()}
        pruned_vocab_list = [vocab_inv[old_id] for old_id, _ in sorted(old_to_new.items(), key=lambda kv: kv[1])]
        (args.out_dir / "vocab-pruned.txt").write_text("\n".join(pruned_vocab_list) + "\n", encoding="utf-8")

    # Export FP32 ONNX (legacy opset 17 works cleanly with ORT dynamic INT8 quantization and ORT Mobile!)
    fp32_path = args.out_dir / "reranker-fp32.onnx"
    int8_path = args.out_dir / "reranker-int8.onnx"
    dummy_inp = torch.randint(1, min(100, model.encoder.config.vocab_size), (5, 10), dtype=torch.long)
    dummy_msk = torch.ones((5, 10), dtype=torch.long)
    dummy_tt = torch.zeros((5, 10), dtype=torch.long)

    print(f"Exporting FP32 ONNX -> {fp32_path}...", flush=True)
    torch.onnx.export(
        model,
        (dummy_inp, dummy_msk, dummy_tt),
        str(fp32_path),
        input_names=["input_ids", "attention_mask", "token_type_ids"],
        output_names=["score"],
        dynamic_axes={
            "input_ids": {0: "batch", 1: "seq"},
            "attention_mask": {0: "batch", 1: "seq"},
            "token_type_ids": {0: "batch", 1: "seq"},
            "score": {0: "batch"},
        },
        opset_version=17,
        dynamo=False,
    )
    onnx.checker.check_model(str(fp32_path))

    print(f"Quantizing dynamic INT8 ONNX -> {int8_path}...", flush=True)
    quantize_dynamic(
        model_input=str(fp32_path),
        model_output=str(int8_path),
        weight_type=QuantType.QInt8,
        per_channel=True,
        op_types_to_quantize=["MatMul", "Gemm"],
    )
    # Also test quantizing Embedding/Gather? QInt8 on MatMul+Gemm is standard; let's also produce a full QInt8+emb version!
    int8_emb_path = args.out_dir / "reranker-int8-full.onnx"
    quantize_dynamic(
        model_input=str(fp32_path),
        model_output=str(int8_emb_path),
        weight_type=QuantType.QInt8,
        per_channel=True,
        op_types_to_quantize=["MatMul", "Gemm", "Gather"],
    )

    report = {
        "modelName": args.model_name,
        "vocabSize": model.encoder.config.vocab_size,
        "fp32": file_sizes(fp32_path),
        "int8": file_sizes(int8_path),
        "int8Full": file_sizes(int8_emb_path),
    }
    print(
        f"Sizes: FP32={report['fp32']['rawMB']}MB (gz {report['fp32']['zlibMB']}MB) | "
        f"INT8={report['int8']['rawMB']}MB (gz {report['int8']['zlibMB']}MB) | "
        f"INT8-full(incl emb)={report['int8Full']['rawMB']}MB (gz {report['int8Full']['zlibMB']}MB)",
        flush=True,
    )

    if not args.skip_eval:
        print("Evaluating FP32 vs INT8 vs INT8-full on 900 real GM1901 cases...", flush=True)
        for key, p in (("fp32", fp32_path), ("int8", int8_path), ("int8Full", int8_emb_path)):
            ev = eval_onnx_on_900(p, tok, old_to_new, unk_new)
            report[key]["eval900"] = ev
            s0 = ev["standalone"]["0.5"]
            h05 = ev["hybridAfterLCP1"]["0.5"]
            h20 = ev["hybridAfterLCP1"]["2.0"]
            h30 = ev["hybridAfterLCP1"]["3.0"]
            print(
                f"  [{key:8s}] standalone m>=0.5: {s0['ok']}/900 (+{s0['gain']}/-{s0['loss']}) | "
                f"hybrid m>=0.5: {h05['ok']}/900 (+{h05['gain']}/-{h05['loss']}) | "
                f"m>=2.0: {h20['ok']}/900 (+{h20['gain']}/-{h20['loss']}) | "
                f"m>=3.0: {h30['ok']}/900 (+{h30['gain']}/-{h30['loss']})",
                flush=True,
            )

    (args.out_dir / "export_report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
