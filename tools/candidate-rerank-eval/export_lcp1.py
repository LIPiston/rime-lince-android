#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Export a conservative-exact-pair-table JSON to compact binary LCP1 format.

LCP1 layout (little-endian):
  Header (20 bytes):
    0..3:   magic "LCP1"
    4..5:   version = 1 (uint16)
    6..7:   minCount (uint16)
    8..11:  contextCount (uint32)
    12..15: pairCount (uint32)
    16..19: stringPoolBytes (uint32)
  Context table (contextCount * 12 bytes, sorted by raw UTF-8 bytes unsigned):
    uint32 strOffset, uint16 strLen, uint16 entryCount, uint32 firstEntryIndex
  Pair table (pairCount * 8 bytes, sorted within each context by raw UTF-8 bytes unsigned):
    uint32 strOffset, uint16 strLen, uint16 count (clamped 1..65535)
  String pool (stringPoolBytes): deduplicated UTF-8 byte slices.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import struct
from pathlib import Path

MAGIC = b"LCP1"
VERSION = 1
HEADER_FMT = "<4sHHIII"
CONTEXT_FMT = "<IHHI"
PAIR_FMT = "<IHH"


def encode_lcp1(table: dict[str, dict[str, int]], min_count: int = 2) -> bytes:
    if not (1 <= min_count <= 65535):
        raise ValueError(f"min_count out of range: {min_count}")

    pool = bytearray()
    interned: dict[bytes, tuple[int, int]] = {}

    def intern(text: str) -> tuple[int, int]:
        raw = text.encode("utf-8")
        if len(raw) > 65535:
            raise ValueError(f"String exceeds uint16 byte length: {text!r}")
        hit = interned.get(raw)
        if hit is not None:
            return hit
        offset = len(pool)
        pool.extend(raw)
        entry = (offset, len(raw))
        interned[raw] = entry
        return entry

    ctx_records = []
    pair_records = []
    sorted_contexts = sorted(
        ((ctx.encode("utf-8"), ctx, cmap) for ctx, cmap in table.items() if ctx and cmap),
        key=lambda item: item[0],
    )
    for _, ctx, cmap in sorted_contexts:
        entries = sorted(
            (
                (cand.encode("utf-8"), cand, max(1, min(65535, int(cnt))))
                for cand, cnt in cmap.items()
                if cand and int(cnt) >= min_count
            ),
            key=lambda item: item[0],
        )
        if not entries:
            continue
        ctx_off, ctx_len = intern(ctx)
        first_idx = len(pair_records)
        if len(entries) > 65535:
            raise ValueError(f"Context {ctx!r} exceeds uint16 entryCount")
        for _, cand, cnt in entries:
            cand_off, cand_len = intern(cand)
            pair_records.append((cand_off, cand_len, cnt))
        ctx_records.append((ctx_off, ctx_len, len(entries), first_idx))

    out = bytearray()
    out.extend(
        struct.pack(
            HEADER_FMT,
            MAGIC,
            VERSION,
            min_count,
            len(ctx_records),
            len(pair_records),
            len(pool),
        )
    )
    for rec in ctx_records:
        out.extend(struct.pack(CONTEXT_FMT, *rec))
    for rec in pair_records:
        out.extend(struct.pack(PAIR_FMT, *rec))
    out.extend(pool)
    return bytes(out)


def decode_lcp1(data: bytes) -> tuple[int, dict[str, dict[str, int]]]:
    header_size = struct.calcsize(HEADER_FMT)
    if len(data) < header_size:
        raise ValueError("Truncated LCP1 header")
    magic, version, min_count, ctx_count, pair_count, pool_bytes = struct.unpack_from(HEADER_FMT, data, 0)
    if magic != MAGIC:
        raise ValueError(f"Invalid LCP1 magic: {magic!r}")
    if version != VERSION:
        raise ValueError(f"Unsupported LCP1 version: {version}")
    ctx_off = header_size
    ctx_size = struct.calcsize(CONTEXT_FMT)
    pair_off = ctx_off + ctx_count * ctx_size
    pair_size = struct.calcsize(PAIR_FMT)
    pool_off = pair_off + pair_count * pair_size
    if pool_off + pool_bytes != len(data):
        raise ValueError("LCP1 byte length mismatch")

    pool = data[pool_off:pool_off + pool_bytes]
    table: dict[str, dict[str, int]] = {}
    prev_ctx: bytes | None = None
    for i in range(ctx_count):
        s_off, s_len, e_cnt, first = struct.unpack_from(CONTEXT_FMT, data, ctx_off + i * ctx_size)
        if s_off + s_len > pool_bytes or first + e_cnt > pair_count:
            raise ValueError("Out-of-bounds LCP1 context record")
        raw_ctx = pool[s_off:s_off + s_len]
        if prev_ctx is not None and raw_ctx <= prev_ctx:
            raise ValueError("LCP1 context table not strictly sorted")
        prev_ctx = raw_ctx
        inner: dict[str, int] = {}
        prev_cand: bytes | None = None
        for j in range(e_cnt):
            c_off, c_len, cnt = struct.unpack_from(PAIR_FMT, data, pair_off + (first + j) * pair_size)
            if c_off + c_len > pool_bytes:
                raise ValueError("Out-of-bounds LCP1 pair record")
            raw_cand = pool[c_off:c_off + c_len]
            if prev_cand is not None and raw_cand <= prev_cand:
                raise ValueError("LCP1 pair slice not strictly sorted")
            prev_cand = raw_cand
            inner[raw_cand.decode("utf-8")] = cnt
        table[raw_ctx.decode("utf-8")] = inner
    return min_count, table


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    doc = json.loads(args.input.read_text(encoding="utf-8"))
    min_count = int(doc["minCount"])
    table = doc["table"]
    encoded = encode_lcp1(table, min_count=min_count)
    decoded_min, decoded_table = decode_lcp1(encoded)
    if decoded_min != min_count or decoded_table != {
        ctx: {k: min(65535, int(v)) for k, v in cmap.items() if int(v) >= min_count}
        for ctx, cmap in table.items()
        if any(int(v) >= min_count for v in cmap.values())
    }:
        raise ValueError("LCP1 round-trip verification failed")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(encoded)
    print(json.dumps({
        "output": str(args.output),
        "bytes": len(encoded),
        "sha256": hashlib.sha256(encoded).hexdigest(),
        "minCount": min_count,
        "contextCount": len(decoded_table),
        "pairCount": sum(len(v) for v in decoded_table.values()),
    }, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
