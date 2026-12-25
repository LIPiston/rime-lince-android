#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Generate and audit frozen C1-B-v2 corpus-derived homophone requests offline.

Uses only the frozen, attributed Tatoeba Mandarin snapshot (`train` split only;
`dev` and `test` splits stay isolated) and read-only Rime pinyin lexicons.
Never reads or filters against real Rime menus, never uses suffix matching,
never modifies product candidate order, and never infers missing counts.
"""

import argparse
import bz2
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import re

import context_scores as scores

SPLIT_RULE = "normalized-sha256-first8-mod100: test0..9/dev10..19/train20..99"
CONTEXT_SPLIT_RULE = (
    "sha256(context)-first8-mod100: heldout0..9/dev10..19/train20..99; "
    "no train or dev/test overlap"
)
MAX_INPUT_BYTES = 24


def sha256_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def han_word(text):
    return isinstance(text, str) and 1 <= len(text) <= 16 and all(
        0x3400 <= ord(c) <= 0x4DBF or 0x4E00 <= ord(c) <= 0x9FFF for c in text)


def load_dictionary_pinyin(dict_paths):
    """Load word set for max-match tokenization and word -> ASCII pinyin mapping."""
    words = set()
    word_to_pinyins = defaultdict(set)
    hashes = {}
    for path in dict_paths:
        raw = path.read_bytes()
        hashes[path.name] = hashlib.sha256(raw).hexdigest()
        for line in raw.decode("utf-8").splitlines():
            word, sep, rest = line.partition("\t")
            if sep and han_word(word) and len(word) <= 8:
                words.add(word)
                fields = rest.strip().split("\t")
                if fields:
                    pinyin = "".join(fields[0].split())
                    if 2 <= len(pinyin) <= MAX_INPUT_BYTES and re.fullmatch(r"[a-z]+", pinyin):
                        word_to_pinyins[word].add(pinyin)
    return words, word_to_pinyins, hashes


def max_match_tokens(text, words):
    result, offset = [], 0
    while offset < len(text):
        word = text[offset]
        for size in range(min(8, len(text) - offset), 1, -1):
            if text[offset:offset + size] in words:
                word = text[offset:offset + size]
                break
        result.append(word)
        offset += len(word)
    return result


def sentence_split(text):
    digest = hashlib.sha256(text.encode("utf-8")).hexdigest()
    bucket = int(digest[:8], 16) % 100
    split = "test" if bucket < 10 else "dev" if bucket < 20 else "train"
    return digest, split


def context_bucket(context):
    return int(hashlib.sha256(context.encode("utf-8")).hexdigest()[:8], 16) % 100


def build_train_counts(corpus_path, words, normalizer, *, min_count=2):
    """Build a full (non-Top4-truncated) train-split adjacent-token count table."""
    if min_count < 2:
        raise ValueError("min_count must be >= 2")
    counts = Counter()
    seen_digests = set()
    split_sentences = Counter()
    skipped_unattributed = 0
    authors = set()
    with bz2.open(corpus_path, "rt", encoding="utf-8") as stream:
        for line in stream:
            row = line.rstrip("\n").split("\t")
            if len(row) != 6 or row[1] != "cmn":
                continue
            if row[3] in ("", "\\N"):
                skipped_unattributed += 1
                continue
            text = normalizer(row[2]).strip()
            digest, split = sentence_split(text)
            if digest in seen_digests:
                continue
            seen_digests.add(digest)
            split_sentences[split] += 1
            if split != "train":
                continue
            authors.add(row[3])
            pairs = set()
            # Never bridge punctuation, Latin letters, or digits.
            for chunk in re.findall(r"[\u3400-\u4dbf\u4e00-\u9fff]+", text):
                if not 2 <= len(chunk) <= 80:
                    continue
                parts = max_match_tokens(chunk, words)
                for index in range(len(parts) - 1):
                    for size in (1, 2):
                        if index + 1 >= size:
                            context = "".join(parts[idx] for idx in range(index + 1 - size, index + 1))
                            if len(context) <= 8:
                                pairs.add((context, parts[index + 1]))
            for context, candidate in pairs:
                if context_bucket(context) >= 20:
                    counts[(context, candidate)] += 1
    filtered = {pair: count for pair, count in counts.items() if count >= min_count}
    return {
        "counts": filtered,
        "totalTrainPairsAll": len(counts),
        "totalTrainPairsMinCount": len(filtered),
        "splitSentences": dict(sorted(split_sentences.items())),
        "skippedUnattributed": skipped_unattributed,
        "trainAuthorCount": len(authors),
    }


def group_homophones(counts, word_to_pinyins, *, max_groups=None):
    """Group (context, pinyin) with >=2 distinct counted Han candidates."""
    by_ctx_py = defaultdict(list)
    for (context, candidate), count in sorted(counts.items()):
        pinyins = word_to_pinyins.get(candidate)
        if not pinyins:
            continue
        for pinyin in sorted(pinyins):
            by_ctx_py[(context, pinyin)].append({"text": candidate, "clippedSentenceCount": int(count)})
    groups = []
    for (context, pinyin), rows in by_ctx_py.items():
        # Deduplicate by candidate text defensively.
        unique = {}
        for row in rows:
            unique[row["text"]] = max(unique.get(row["text"], 0), row["clippedSentenceCount"])
        if len(unique) < 2:
            continue
        candidates = sorted(
            [{"text": text, "clippedSentenceCount": cnt} for text, cnt in unique.items()],
            key=lambda item: (-item["clippedSentenceCount"], item["text"]),
        )
        groups.append({
            "context": context,
            "input": pinyin,
            "candidates": candidates,
            "totalSentenceCount": sum(item["clippedSentenceCount"] for item in candidates),
        })
    groups.sort(key=lambda g: (-g["totalSentenceCount"], g["context"], g["input"]))
    if max_groups is not None:
        groups = groups[:max_groups]
    requests = []
    for idx, group in enumerate(groups, start=1):
        requests.append({
            "id": f"c1bv2-{idx:03d}",
            "kind": "corpus-homophone",
            "split": "train-offline-audit",
            "allowed": True,
            "context": group["context"],
            "input": group["input"],
            "source": scores.CORPUS_SOURCE,
            "expectedCandidates": group["candidates"],
            "totalSentenceCount": group["totalSentenceCount"],
            "coverageCaseId": f"c1bv2-{idx:03d}",
        })
    return requests


def count_top4_surviving_groups(requests, top4_entries):
    """Read-only comparison: how many homophone groups survive Top-4 truncation."""
    surviving = 0
    for req in requests:
        rows = top4_entries.get(req["context"])
        if not isinstance(rows, list):
            continue
        origins = {s for row in rows for s in row.get("sources", [])}
        if origins != {scores.CORPUS_SOURCE}:
            continue
        top4_words = {row["candidate"] for row in rows}
        hits = sum(1 for cand in req["expectedCandidates"] if cand["text"] in top4_words)
        if hits >= 2:
            surviving += 1
    return surviving


def join_coverage(requests, coverage_document):
    """Strictly join frozen v2 requests against an optional C1-A coverage report."""
    cases = {}
    if coverage_document is not None:
        if (not isinstance(coverage_document, dict) or
                coverage_document.get("formatVersion") != 1 or
                not isinstance(coverage_document.get("casesDetail"), list)):
            raise ValueError("unsupported C1-A coverage report")
        for case in coverage_document["casesDetail"]:
            if isinstance(case, dict) and isinstance(case.get("id"), str):
                cases[case["id"]] = case

    metrics = Counter({
        "requests": len(requests),
        "corpusSameSourceGroups": len(requests),
        "corpusCandidateCount": sum(len(r["expectedCandidates"]) for r in requests),
        "coverageCasesMatched": 0,
        "coverageCasesMissing": 0,
        "completeCoverageCandidates": 0,
        "inputCoverageUnknownCandidates": 0,
        "comparableCandidateGroups": 0,
    })
    group_results = []
    for req in requests:
        case = cases.get(req["coverageCaseId"])
        matched = case is not None and case.get("status") == "ok" and case.get("input") == req["input"]
        if matched:
            metrics["coverageCasesMatched"] += 1
        else:
            metrics["coverageCasesMissing"] += 1
        rows_by_text = defaultdict(list)
        if matched:
            for row in case.get("rows", []):
                rows_by_text[row.get("realText")].append(row)
        input_bytes = len(req["input"].encode("utf-8"))
        verified_texts = set()
        details = []
        for cand in req["expectedCandidates"]:
            text = cand["text"]
            matching_rows = rows_by_text.get(text, []) if matched else []
            verified = (
                len(matching_rows) == 1 and
                matching_rows[0].get("kind") == "complete" and
                matching_rows[0].get("oracleStatus") == "verified-complete" and
                matching_rows[0].get("probeStart") == 0 and
                matching_rows[0].get("probeEnd") == input_bytes
            )
            if verified:
                metrics["completeCoverageCandidates"] += 1
                verified_texts.add(text)
                reason = "verified-complete"
            else:
                metrics["inputCoverageUnknownCandidates"] += 1
                reason = "coverage-case-missing" if not matched else (
                    "coverage-ambiguous-text" if len(matching_rows) > 1 else
                    "coverage-" + str(matching_rows[0].get("kind") if matching_rows else "row-missing")
                )
            details.append({
                "text": text,
                "clippedSentenceCount": cand["clippedSentenceCount"],
                "coverageVerified": verified,
                "coverageReason": reason,
            })
        comparable = len(verified_texts) >= 2
        if comparable:
            metrics["comparableCandidateGroups"] += 1
        group_results.append({
            "id": req["id"],
            "context": req["context"],
            "input": req["input"],
            "coverageCaseMatched": matched,
            "verifiedCompleteCount": len(verified_texts),
            "comparableCandidateGroup": comparable,
            "candidates": details,
        })
    return dict(metrics), group_results


def build_documents(corpus_path, lock_path, dict_paths, manifest_path, top4_entries_path,
                    *, min_count=2, normalizer=None, coverage_path=None):
    lock = json.loads(lock_path.read_text(encoding="utf-8"))
    tatoeba_lock = lock["tatoeba"]
    corpus_sha = sha256_file(corpus_path)
    if corpus_sha != tatoeba_lock["sha256"]:
        raise ValueError(f"corpus SHA-256 mismatch: expected {tatoeba_lock['sha256']}, got {corpus_sha}")

    if normalizer is None:
        from opencc import OpenCC
        cc = OpenCC("t2s")
        normalizer = cc.convert

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest_dict_hashes = manifest.get("corpus_build", {}).get("dictionary_hashes", {})
    words, word_to_pinyins, actual_dict_hashes = load_dictionary_pinyin(dict_paths)
    dict_manifest_drift = {}
    for name, actual in sorted(actual_dict_hashes.items()):
        expected = manifest_dict_hashes.get(name)
        dict_manifest_drift[name] = {
            "actualSha256": actual,
            "manifestSha256": expected,
            "matchesManifest": expected == actual,
        }

    stats = build_train_counts(corpus_path, words, normalizer, min_count=min_count)
    requests = group_homophones(stats["counts"], word_to_pinyins)

    top4_entries = json.loads(top4_entries_path.read_text(encoding="utf-8"))
    top4_surviving = count_top4_surviving_groups(requests, top4_entries)

    coverage_doc = None
    coverage_sha = None
    if coverage_path is not None:
        raw_cov = coverage_path.read_bytes()
        coverage_sha = hashlib.sha256(raw_cov).hexdigest()
        coverage_doc = json.loads(raw_cov)
    join_metrics, group_results = join_coverage(requests, coverage_doc)

    requests_doc = {
        "formatVersion": 1,
        "purpose": "c1b-v2-corpus-homophone-requests",
        "frozenBeforeMenuAudit": True,
        "contextAuthoring": (
            "Derived deterministically from the train split of the frozen attributed "
            "Tatoeba Mandarin snapshot (CC-BY-2.0-FR) and read-only Rime pinyin lexicons. "
            "Generated without reading or filtering against real Rime menus; do not edit after freezing."
        ),
        "source": {
            "id": scores.CORPUS_SOURCE,
            "file": tatoeba_lock["file"],
            "sha256": corpus_sha,
            "license": tatoeba_lock["license"],
            "licenseUrl": tatoeba_lock["license_url"],
            "snapshotUtc": tatoeba_lock["snapshot_utc"],
            "splitRule": SPLIT_RULE,
            "contextSplitRule": CONTEXT_SPLIT_RULE,
            "usedSplit": "train-only (dev and test isolated)",
            "minSentenceCount": min_count,
        },
        "dictionaryHashes": actual_dict_hashes,
        "dictionaryManifestDrift": dict_manifest_drift,
        "generator": {
            "script": "tools/candidate-rerank-eval/c1b_v2_corpus_requests.py",
            "scriptSha256": sha256_file(Path(__file__)),
            "normalization": "OpenCC t2s",
            "maxMatchLength": 8,
            "contextTokenSizes": [1, 2],
            "maxContextChars": 8,
            "maxInputBytes": MAX_INPUT_BYTES,
        },
        "requests": requests,
    }
    requests_bytes = (json.dumps(requests_doc, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")
    requests_sha = hashlib.sha256(requests_bytes).hexdigest()

    coverage_pending = join_metrics["coverageCasesMissing"] > 0
    comparable_groups = join_metrics["comparableCandidateGroups"]
    audit_doc = {
        "kind": "offline-c1b-v2-corpus-homophone-audit",
        "formatVersion": 1,
        "source": requests_doc["source"],
        "requestsSha256": requests_sha,
        "dictionaryManifestDrift": dict_manifest_drift,
        "splitSentences": stats["splitSentences"],
        "skippedUnattributed": stats["skippedUnattributed"],
        "trainAuthorCount": stats["trainAuthorCount"],
        "totalTrainPairsAll": stats["totalTrainPairsAll"],
        "totalTrainPairsMinCount": stats["totalTrainPairsMinCount"],
        "top4TruncationComparison": {
            "fullTrainHomophoneGroups": len(requests),
            "survivingTop4EntriesGroups": top4_surviving,
            "droppedByTop4Truncation": len(requests) - top4_surviving,
            "note": (
                "Full train counts are non-Top4-truncated distinct sentence counts from "
                "tatoeba-cmn-20261219; not calibrated probabilities and never mixed with "
                "lufsx manual overrides or generic fallbacks."
            ),
        },
        "coverageEvidence": {
            "provided": coverage_path is not None,
            "sha256": coverage_sha,
        },
        "metrics": join_metrics,
        "threshold": {
            "requiredComparableCandidatesPerGroup": 2,
            "requiredComparableGroups": 1,
            "comparableCandidateGroups": comparable_groups,
            "passed": comparable_groups >= 1,
        },
        "blocking": {
            "corpusDataInsufficient": len(requests) == 0,
            "oracleCoveragePending": coverage_pending,
            "canAdvanceToC1C": False,
            "summary": (
                f"Corpus yields {len(requests)} same-source homophone groups (vs {top4_surviving} "
                f"in Top4 entries.json), but C1-A oracle coverage for these frozen inputs is "
                f"{'pending' if coverage_pending else 'complete'} "
                f"({comparable_groups} verified comparable groups); keep C1-C blocked."
            ),
        },
        "candidateOrderChanged": False,
        "productIntegrated": False,
        "qualityEvaluated": False,
        "directEnergyMeasured": False,
        "groups": group_results,
    }
    return requests_bytes, audit_doc


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--lock", type=Path, required=True)
    parser.add_argument("--dict", dest="dicts", type=Path, action="append", required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--top4-entries", type=Path, required=True)
    parser.add_argument("--min-count", type=int, default=2)
    parser.add_argument("--coverage", type=Path)
    parser.add_argument("--requests-output", type=Path, required=True)
    parser.add_argument("--audit-output", type=Path, required=True)
    args = parser.parse_args()
    try:
        requests_bytes, audit_doc = build_documents(
            args.corpus, args.lock, args.dicts, args.manifest, args.top4_entries,
            min_count=args.min_count, coverage_path=args.coverage,
        )
        with args.requests_output.open("xb") as stream:
            stream.write(requests_bytes)
        with args.audit_output.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(audit_doc, ensure_ascii=False, indent=2, sort_keys=True) + "\n")
        print(json.dumps({
            "requestsSha256": audit_doc["requestsSha256"],
            "metrics": audit_doc["metrics"],
            "top4TruncationComparison": audit_doc["top4TruncationComparison"],
            "blocking": audit_doc["blocking"],
        }, ensure_ascii=False, sort_keys=True))
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"c1b-v2-corpus-requests: {error}\n")


if __name__ == "__main__":
    main()
