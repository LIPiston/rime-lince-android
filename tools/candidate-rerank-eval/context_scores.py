#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Audit a frozen public count source and score synthetic development requests.

This is an offline experiment, not a candidate capture or a product reranker.
It never changes candidate order, infers missing counts, or reads user data.
"""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path


CORPUS_SOURCE = "tatoeba-cmn-20261219"
MAX_FILE_BYTES = 8 * 1024 * 1024
MAX_CANDIDATES = 32
MAX_REQUESTS = 1_000


def read_bytes(path):
    with path.open("rb") as stream:
        data = stream.read(MAX_FILE_BYTES + 1)
    if len(data) > MAX_FILE_BYTES:
        raise ValueError(f"file exceeds offline audit limit: {path.name}")
    return data


def read_json(data):
    def unique_object(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"duplicate JSON key: {key}")
            result[key] = value
        return result

    return json.loads(data, object_pairs_hook=unique_object)


def han(text):
    return isinstance(text, str) and 1 <= len(text) <= 16 and all(
        0x3400 <= ord(c) <= 0x4DBF or 0x4E00 <= ord(c) <= 0x9FFF or
        0x20000 <= ord(c) <= 0x323AF for c in text)


class ContextCountSource:
    def __init__(self, bundle):
        raw_manifest = read_bytes(bundle / "manifest.json")
        manifest = read_json(raw_manifest)
        if (not isinstance(manifest, dict) or
                not isinstance(manifest.get("parameters"), dict) or
                not isinstance(manifest.get("corpus_build"), dict) or
                not isinstance(manifest["corpus_build"].get("parameters"), dict) or
                manifest.get("format") != 1 or manifest.get("kind") != "rime-static-prediction" or
                manifest["parameters"].get("top_k") != 4 or
                manifest["parameters"].get("deduplicate") != "max-weight" or
                manifest["corpus_build"]["parameters"].get("min_count_sentences") != 2):
            raise ValueError("unsupported public count source contract")

        verified = {}
        for name in ("entries.json", "sources.json", "attribution.tsv.bz2", "Tatoeba-NOTICE.txt"):
            data = read_bytes(bundle / name)
            expected = manifest["files"][name]
            if (len(data) != expected["bytes"] or
                    hashlib.sha256(data).hexdigest() != expected["sha256"]):
                raise ValueError(f"source integrity mismatch: {name}")
            verified[name] = data
        registry = read_json(verified["sources.json"])["sources"]
        if not isinstance(registry, dict):
            raise ValueError("invalid source registry")
        source = registry.get(CORPUS_SOURCE)
        if (not isinstance(source, dict) or source.get("purpose") != "experimental-public-corpus" or
                source.get("license") != "CC-BY-2.0-FR" or
                source != manifest.get("sources", {}).get(CORPUS_SOURCE)):
            raise ValueError("public corpus provenance mismatch")

        entries = read_json(verified["entries.json"])
        if not isinstance(entries, dict) or not 1 <= len(entries) <= 100_000:
            raise ValueError("invalid context table")
        self.groups = {}
        self.kinds = {}
        summary = Counter()
        for context, rows in entries.items():
            if context != "$" and not han(context):
                raise ValueError("invalid source context")
            if not isinstance(rows, list) or not 1 <= len(rows) <= 4:
                raise ValueError("invalid source candidate group")
            words, origins, counts = set(), set(), {}
            for row in rows:
                word, weight, sources = row["candidate"], row["weight"], row["sources"]
                if (not han(word) or word in words or type(weight) not in (int, float) or
                        not math.isfinite(weight) or not 0 < weight <= 1_000_000 or
                        not isinstance(sources, list) or not sources or
                        any(not isinstance(s, str) or s not in manifest["sources"] for s in sources)):
                    raise ValueError("invalid source candidate or provenance")
                words.add(word)
                origins.update(sources)
                counts[word] = weight
            if context == "$":
                kind = "generic"
            elif origins == {CORPUS_SOURCE}:
                kind = "corpus"
                if any(not float(n).is_integer() or not 2 <= n <= 100_000 for n in counts.values()):
                    raise ValueError("corpus weights must be clipped sentence counts")
                self.groups[context] = {word: int(n) for word, n in counts.items()}
            elif len(origins) == 1:
                kind = "manual"
            else:
                kind = "mixed"
            self.kinds[context] = kind
            summary[kind + "Contexts"] += 1
            summary[kind + "Pairs"] += len(rows)
        summary["corpusGroupsWithMultipleCandidates"] = sum(len(rows) >= 2 for rows in self.groups.values())
        self.audit = {
            "manifestSha256": hashlib.sha256(raw_manifest).hexdigest(),
            "entriesSha256": manifest["files"]["entries.json"]["sha256"],
            "source": source,
            "attributionSha256": manifest["files"]["attribution.tsv.bz2"]["sha256"],
            "counts": dict(summary),
        }

    def score(self, request):
        if not isinstance(request, dict) or not isinstance(request.get("id"), str) or not request["id"]:
            raise ValueError("request needs a nonempty string id")
        candidates = request.get("candidates")
        if not isinstance(candidates, list) or len(candidates) > MAX_CANDIDATES:
            raise ValueError(f"request needs 0..{MAX_CANDIDATES} candidates")
        seen = set()
        for candidate in candidates:
            if not isinstance(candidate, dict):
                raise ValueError("candidate must be an object")
            index, text = candidate.get("nativeIndex"), candidate.get("text")
            if (type(index) is not int or index < 0 or index in seen or
                    not isinstance(text, str) or not 1 <= len(text) <= 256):
                raise ValueError("invalid candidate text or native identity")
            seen.add(index)
        context = request.get("context")
        allowed = request.get("allowed", False)
        if type(allowed) is not bool:
            raise ValueError("allowed must be boolean")
        if not allowed:
            reason = "privacy-denied"
        elif not han(context):
            reason = "invalid-context"
        else:
            kind = self.kinds.get(context)
            reason = None if kind == "corpus" else "excluded-" + (kind or "unknown-context")
        counts = self.groups[context] if reason is None else {}
        scores = [{"text": row["text"], "nativeIndex": row["nativeIndex"],
                   "clippedSentenceCount": counts.get(row["text"])} for row in candidates]
        scored = sum(row["clippedSentenceCount"] is not None for row in scores)
        return {"id": request["id"], "reason": reason, "scores": scores,
                "scoredCandidates": scored, "missingCandidates": len(scores) - scored}


def audit(bundle, requests=None):
    source = ContextCountSource(bundle)
    result = {"kind": "offline-context-count-audit", "formatVersion": 1,
              "sourceAudit": source.audit,
              "scoreUnit": "clipped-distinct-normalized-training-sentence-count",
              "candidateOrderChanged": False,
              "nativeCoverageVerified": False,
              "qualityEvaluated": False}
    if requests is not None:
        if (not isinstance(requests, dict) or requests.get("purpose") != "synthetic-development" or
                not isinstance(requests.get("requests"), list) or
                not 1 <= len(requests["requests"]) <= MAX_REQUESTS):
            raise ValueError("requests require purpose=synthetic-development and 1..1000 requests")
        rows = [source.score(request) for request in requests["requests"]]
        if len({row["id"] for row in rows}) != len(rows):
            raise ValueError("duplicate request id")
        result["requests"] = rows
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--requests", type=Path, help="Synthetic development inputs only")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        raw_requests = read_bytes(args.requests) if args.requests else None
        requests = read_json(raw_requests) if raw_requests is not None else None
        result = audit(args.bundle, requests)
        result["toolSha256"] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
        if raw_requests is not None:
            result["requestsSha256"] = hashlib.sha256(raw_requests).hexdigest()
        # Never overwrite an existing experiment or any source bundle file.
        with args.output.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2) + "\n")
        print(json.dumps(result["sourceAudit"]["counts"], sort_keys=True))
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"context-score audit: {error}\n")


if __name__ == "__main__":
    main()
