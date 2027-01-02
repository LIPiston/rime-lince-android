#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Pack the frozen P1D-v4 arm_general_u1_kl projected INT8 graphs into one native blob.

The Android keyboard embeds a small C++ scorer in libdirect-rime.so and reads a
flat app-private weight file; no ONNX Runtime dependency is added to the APK.
Requires numpy and onnx (host build environment only; never runs on device).

Blob layout (little endian, header 64 bytes):
  0  char[4] magic "RLU1"
  4  u32 version (1)
  8  u32 hidden (256)
 12  u32 layers (3)
 16  u32 vocab (5483)
 20  u32 input_dim (768)
 24  u32 embedding_zero_point
 28  u32 vocab_entries (single-codepoint entries)
 32  u32 reserved0
 36  u32 reserved1
 40  u64 total_bytes
 48  u64 payload_checksum (FNV-1a 64 over payload bytes)
 56  f32 embedding_scale
 60  u32 reserved2
 64  payload:
     u8   embeddings          [vocab][hidden]
     u32  vocab_codepoints    [vocab_entries]   (sorted ascending)
     u32  vocab_ids           [vocab_entries]
     i8   proj_wt             [input_dim][hidden]   (transposed rows)
     f32  proj_scale          [input_dim]
     f32  proj_bias           [input_dim]
     i32  proj_colsum         [input_dim]
     per layer l in 0..2:
       if l > 0:
         i8  in_wt            [input_dim][hidden]
         f32 in_scale         [input_dim]
         f32 in_bias          [input_dim]
         i32 in_colsum        [input_dim]
       i8   hid_wt            [input_dim][hidden]
       f32  hid_scale         [input_dim]
       f32  hid_bias          [input_dim]
       i32  hid_colsum        [input_dim]
     i8   head_wt             [vocab][hidden]
     f32  head_scale          [vocab]
     f32  head_bias           [vocab]
     i32  head_colsum         [vocab]
"""
import argparse
import hashlib
import json
import struct
from pathlib import Path

import numpy as np
import onnx
from onnx import numpy_helper

MAGIC = b"RLU1"
VERSION = 1
HIDDEN = 256
LAYERS = 3
INPUT_DIM = 768
HEADER = struct.Struct("<4sIIIIIIIIIQQfI")

GRAPH_FILES = (
    "input-projection.onnx",
    "core-projected.onnx",
    "frontier-quant.onnx",
    "batched-head-softmax.onnx",
)


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as stream:
        for block in iter(lambda: stream.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def fnv1a64(data):
    value = 1469598103934665603
    for byte in data:
        value ^= byte
        value = (value * 1099511628211) & 0xFFFFFFFFFFFFFFFF
    return value


def initializers(path):
    model = onnx.load(path)
    ops = sorted({node.op_type for node in model.graph.node})
    return {item.name: numpy_helper.to_array(item) for item in model.graph.initializer}, ops


def weight(tables, prefix, rows, cols):
    quantized = tables[prefix + "weight_Transposed_quantized"]
    scale = tables[prefix + "weight_Transposed_scale"]
    zero = tables[prefix + "weight_Transposed_zero_point"]
    bias = tables[prefix + "bias"]
    assert quantized.dtype == np.int8 and quantized.shape == (rows, cols), (prefix, quantized.dtype, quantized.shape)
    assert scale.dtype == np.float32 and scale.shape == (cols,)
    assert zero.dtype.kind in "iu" and zero.shape == (cols,) and int(zero.max()) == int(zero.min()) == 0
    assert bias.dtype == np.float32 and bias.shape == (cols,)
    assert np.isfinite(scale).all() and (scale > 0).all()
    assert np.isfinite(bias).all()
    transposed = np.ascontiguousarray(quantized.T)  # [cols][rows]
    colsum = quantized.astype(np.int64).sum(axis=0)
    assert colsum.min() >= -2**31 and colsum.max() < 2**31
    return transposed, scale.astype(np.float32), bias.astype(np.float32), colsum.astype(np.int32)


def build(graphs, vocab_path, out_path):
    projection, proj_ops = initializers(graphs / GRAPH_FILES[0])
    core, core_ops = initializers(graphs / GRAPH_FILES[1])
    _frontier, frontier_ops = initializers(graphs / GRAPH_FILES[2])
    head, head_ops = initializers(graphs / GRAPH_FILES[3])

    vocab_lines = Path(vocab_path).read_text(encoding="utf-8").splitlines()
    assert len(vocab_lines) == 5483, len(vocab_lines)
    assert vocab_lines[1] == "[UNK]" and vocab_lines[2] == "[CLS]"
    entries = sorted((ord(line), index) for index, line in enumerate(vocab_lines) if len(line) == 1)
    assert entries and entries[0][1] >= 3
    for (left, _), (right, _) in zip(entries, entries[1:]):
        assert left < right

    embeddings = projection["embedding.weight_quantized"]
    embedding_scale = projection["embedding.weight_scale"]
    embedding_zero = projection["embedding.weight_zero_point"]
    assert embeddings.dtype == np.uint8 and embeddings.shape == (5483, HIDDEN)
    assert int(embedding_zero) == 129 and float(embedding_scale) > 0

    proj_wt, proj_scale, proj_bias, proj_colsum = weight(projection, "inputs.0.", HIDDEN, INPUT_DIM)

    fixed = core["fixed_gate_sizes"]
    assert list(fixed) == [HIDDEN, HIDDEN, HIDDEN]
    layers = []
    for layer in range(LAYERS):
        input_part = None
        if layer > 0:
            input_part = weight(core, f"inputs.{layer}.", HIDDEN, INPUT_DIM)
        hidden_part = weight(core, f"hiddens.{layer}.", HIDDEN, INPUT_DIM)
        layers.append((input_part, hidden_part))

    head_wt, head_scale, head_bias, head_colsum = weight(head, "head.", HIDDEN, 5483)
    assert list(head["column_sum"].astype(np.int32)) == list(head_colsum)
    assert int(head["a_zero"]) == 0

    chunks = [np.ascontiguousarray(embeddings).tobytes()]
    chunks.append(np.asarray([cp for cp, _ in entries], dtype="<u4").tobytes())
    chunks.append(np.asarray([idx for _, idx in entries], dtype="<u4").tobytes())

    def add_weight(item):
        transposed, scale, bias, colsum = item
        chunks.append(transposed.tobytes())
        chunks.append(scale.astype("<f4").tobytes())
        chunks.append(bias.astype("<f4").tobytes())
        chunks.append(colsum.astype("<i4").tobytes())

    add_weight((proj_wt, proj_scale, proj_bias, proj_colsum))
    for input_part, hidden_part in layers:
        if input_part is not None:
            add_weight(input_part)
        add_weight(hidden_part)
    add_weight((head_wt, head_scale, head_bias, head_colsum))

    payload = b"".join(chunks)
    total_bytes = HEADER.size + len(payload)
    header = HEADER.pack(
        MAGIC, VERSION, HIDDEN, LAYERS, 5483, INPUT_DIM,
        int(embedding_zero), len(entries), 0, 0,
        total_bytes, fnv1a64(payload), float(np.float32(embedding_scale)), 0,
    )
    assert len(header) == HEADER.size == 64
    blob = header + payload
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(blob)

    manifest = {
        "format": "RLU1",
        "version": VERSION,
        "bytes": len(blob),
        "sha256": sha256_file(out_path),
        "payload_checksum": f"0x{fnv1a64(payload):016x}",
        "hidden": HIDDEN,
        "layers": LAYERS,
        "vocab": 5483,
        "input_dim": INPUT_DIM,
        "embedding_zero_point": int(embedding_zero),
        "embedding_scale": float(np.float32(embedding_scale)),
        "vocab_entries": len(entries),
        "sources": {
            name: sha256_file(graphs / name) for name in GRAPH_FILES
        } | {
            "vocab": sha256_file(vocab_path),
        },
        "ops": {
            "input-projection": proj_ops,
            "core-projected": core_ops,
            "frontier-quant": frontier_ops,
            "batched-head-softmax": head_ops,
        },
    }
    manifest_path = out_path.with_suffix(out_path.suffix + ".manifest.json")
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return manifest, manifest_path


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--graphs", type=Path, required=True, help="directory with the four frozen ONNX graphs")
    parser.add_argument("--vocab", type=Path, required=True, help="vocab-pruned.txt (5,483 lines)")
    parser.add_argument("--out", type=Path, required=True, help="output blob path")
    args = parser.parse_args()
    manifest, manifest_path = build(args.graphs, args.vocab, args.out)
    print(json.dumps({"out": str(args.out), "manifest": str(manifest_path),
                      "bytes": manifest["bytes"], "sha256": manifest["sha256"],
                      "payload_checksum": manifest["payload_checksum"]}, indent=2))


if __name__ == "__main__":
    main()
