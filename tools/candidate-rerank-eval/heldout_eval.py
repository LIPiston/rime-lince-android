#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Offline train/dev/test held-out evaluation protocol for context reranking.

Method contract:
- Sentence-hash split (OpenCC t2s -> dedup -> sha256(text)[:8] % 100):
  test 0..9, dev 10..19, train 20..99. Normalized unique sentences NEVER cross
  splits (zero sentence/duplicate leakage).
- Context overlap between train and dev/test is allowed because generalization
  across occurrences of a context is the estimand. Author overlap is explicitly
  measured and reported.
- Candidate requests and predicted scores are derived strictly from the train
  split + read-only pinyin dictionaries; dev/test labels and real Rime menus
  are NEVER consulted during request generation.
- Missing held-out observations remain explicitly counted and are never treated
  as negative scores. Bootstrap CIs require >= 30 independent units.
"""

import argparse
import bz2
from collections import Counter, defaultdict
import hashlib
import json
import math
from pathlib import Path
import random
import re

import context_scores as scores

SPLIT_RULE = "normalized-sha256-first8-mod100: test0..9/dev10..19/train20..99"
MIN_BOOTSTRAP_UNITS = 30
MAX_INPUT_BYTES = 24


def sha256_file(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def han_word(text):
    return isinstance(text, str) and 1 <= len(text) <= 16 and all(
        0x3400 <= ord(c) <= 0x4DBF or 0x4E00 <= ord(c) <= 0x9FFF for c in text)


def load_dictionary_pinyin(dict_paths):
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


def split_corpus(corpus_path, words, normalizer):
    """Split attributed sentences strictly by normalized sentence SHA-256."""
    seen_digests = {}
    counts = {"train": Counter(), "dev": Counter(), "test": Counter()}
    authors_by_split = {"train": set(), "dev": set(), "test": set()}
    pair_authors = {"train": defaultdict(Counter), "dev": defaultdict(Counter), "test": defaultdict(Counter)}
    split_sentences = Counter()
    skipped_duplicates = 0
    skipped_unattributed = 0
    with bz2.open(corpus_path, "rt", encoding="utf-8") as stream:
        for line in stream:
            row = line.rstrip("\n").split("\t")
            if len(row) != 6 or row[1] != "cmn":
                continue
            author = row[3]
            if author in ("", "\\N"):
                skipped_unattributed += 1
                continue
            text = normalizer(row[2]).strip()
            digest = hashlib.sha256(text.encode("utf-8")).hexdigest()
            if digest in seen_digests:
                skipped_duplicates += 1
                continue
            bucket = int(digest[:8], 16) % 100
            split = "test" if bucket < 10 else "dev" if bucket < 20 else "train"
            seen_digests[digest] = split
            split_sentences[split] += 1
            authors_by_split[split].add(author)
            pairs = set()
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
            for pair in pairs:
                counts[split][pair] += 1
                pair_authors[split][pair][author] += 1

    # Explicitly verify zero normalized-sentence overlap across splits.
    split_sets = defaultdict(set)
    for digest, split in seen_digests.items():
        split_sets[split].add(digest)
    leakage = (
        len(split_sets["train"] & split_sets["dev"]) +
        len(split_sets["train"] & split_sets["test"]) +
        len(split_sets["dev"] & split_sets["test"])
    )
    if leakage != 0:
        raise ValueError(f"sentence leakage detected: {leakage}")

    author_stats = {
        "trainAuthors": len(authors_by_split["train"]),
        "devAuthors": len(authors_by_split["dev"]),
        "testAuthors": len(authors_by_split["test"]),
        "trainDevOverlap": len(authors_by_split["train"] & authors_by_split["dev"]),
        "trainTestOverlap": len(authors_by_split["train"] & authors_by_split["test"]),
        "devTestOverlap": len(authors_by_split["dev"] & authors_by_split["test"]),
        "trainTestOverlapFractionOfTest": round(
            len(authors_by_split["train"] & authors_by_split["test"]) /
            max(1, len(authors_by_split["test"])), 4),
    }
    return {
        "counts": counts,
        "pairAuthors": pair_authors,
        "splitSentences": dict(sorted(split_sentences.items())),
        "skippedDuplicates": skipped_duplicates,
        "skippedUnattributed": skipped_unattributed,
        "sentenceLeakageCount": leakage,
        "authorStats": author_stats,
    }


def generate_train_requests(train_counts, word_to_pinyins, *, min_count=2):
    """Build homophone requests purely from train counts and dictionary pinyins."""
    if min_count < 2:
        raise ValueError("min_count must be >= 2")
    by_ctx_py = defaultdict(list)
    for (context, candidate), count in sorted(train_counts.items()):
        if count < min_count:
            continue
        pinyins = word_to_pinyins.get(candidate)
        if not pinyins:
            continue
        for pinyin in sorted(pinyins):
            by_ctx_py[(context, pinyin)].append((candidate, int(count)))
    groups = []
    for (context, pinyin), rows in by_ctx_py.items():
        unique = {}
        for text, cnt in rows:
            unique[text] = max(unique.get(text, 0), cnt)
        if len(unique) < 2:
            continue
        candidates = [
            {"text": text, "trainCount": cnt}
            for text, cnt in sorted(unique.items(), key=lambda kv: (-kv[1], kv[0]))
        ]
        groups.append({
            "context": context,
            "input": pinyin,
            "candidates": candidates,
            "totalTrainCount": sum(c["trainCount"] for c in candidates),
        })
    groups.sort(key=lambda g: (-g["totalTrainCount"], g["context"], g["input"]))
    requests = []
    for idx, g in enumerate(groups, start=1):
        requests.append({
            "id": f"ho-{idx:03d}",
            "kind": "train-derived-homophone",
            "split": "heldout-protocol-v1",
            "context": g["context"],
            "input": g["input"],
            "source": scores.CORPUS_SOURCE,
            "candidates": g["candidates"],
            "totalTrainCount": g["totalTrainCount"],
        })
    return requests


def _dcg(relevances):
    return sum(rel / math.log2(rank + 2) for rank, rel in enumerate(relevances))


def _rank_metrics(order, heldout_counts):
    """Compute held-out intent metrics for one ranked candidate list."""
    total_obs = sum(heldout_counts.get(text, 0) for text in order)
    if total_obs <= 0:
        return None
    max_obs = max(heldout_counts.get(text, 0) for text in order)
    top1_obs = heldout_counts.get(order[0], 0)
    top1_hit = 1.0 if top1_obs == max_obs and max_obs > 0 else 0.0
    mrr = 0.0
    for rank, text in enumerate(order):
        if heldout_counts.get(text, 0) == max_obs and max_obs > 0:
            mrr = 1.0 / (rank + 1)
            break
    rels = [heldout_counts.get(text, 0) for text in order]
    ideal = sorted(rels, reverse=True)
    idcg = _dcg(ideal)
    ndcg = (_dcg(rels) / idcg) if idcg > 0 else 0.0
    return {
        "totalObs": total_obs,
        "top1Mass": top1_obs / total_obs,
        "top1Hit": top1_hit,
        "mrr": mrr,
        "ndcg": ndcg,
    }


def cluster_bootstrap_diff(group_rows, metric_key, *, iterations=1000, seed=42):
    """Paired cluster bootstrap by context with equal weight per context.

    Estimand: mean over independent context clusters of each context's mean
    paired delta (trainCount - baseline). Unequal cluster sizes therefore do
    not up-weight contexts that contribute more request groups.
    Refuses intervals when independent context clusters < 30.
    """
    by_cluster = defaultdict(list)
    for row in group_rows:
        if row["observed"]:
            by_cluster[row["context"]].append(
                row["trainMetrics"][metric_key] - row["baselineMetrics"][metric_key])
    clusters = sorted(by_cluster.keys())
    if len(clusters) < MIN_BOOTSTRAP_UNITS:
        return {
            "estimand": "equal-weight-context-mean-paired-delta",
            "clusterKey": "context",
            "independentUnits": len(clusters),
            "requiredUnits": MIN_BOOTSTRAP_UNITS,
            "interval95": None,
            "reason": f"insufficient-independent-units (<{MIN_BOOTSTRAP_UNITS})",
        }
    cluster_means = [sum(by_cluster[c]) / len(by_cluster[c]) for c in clusters]
    rng = random.Random(seed)
    deltas = []
    n_clusters = len(cluster_means)
    for _ in range(iterations):
        sample = [cluster_means[rng.randrange(n_clusters)] for _ in range(n_clusters)]
        deltas.append(sum(sample) / n_clusters)
    deltas.sort()
    lo = deltas[int(0.025 * len(deltas))]
    hi = deltas[int(0.975 * len(deltas))]
    return {
        "estimand": "equal-weight-context-mean-paired-delta",
        "clusterKey": "context",
        "independentUnits": n_clusters,
        "requiredUnits": MIN_BOOTSTRAP_UNITS,
        "iterations": iterations,
        "seed": seed,
        "interval95": [round(lo, 6), round(hi, 6)],
        "reason": None,
    }


def evaluate_split(requests, heldout_counts, *, split_name, rime_orders=None):
    """Compare baseline order vs train-count order strictly on held-out counts."""
    observed_groups = 0
    missing_groups = 0
    tie_groups = 0
    both_observed_groups = 0
    total_obs = 0
    group_rows = []
    baseline_source = "rime-native-order" if rime_orders else "alphabetical-placeholder-no-rime-capture"

    for req in requests:
        ctx = req["context"]
        train_map = {c["text"]: c["trainCount"] for c in req["candidates"]}
        if rime_orders and req["id"] in rime_orders:
            base_order = list(rime_orders[req["id"]])
        else:
            base_order = sorted(train_map.keys())
        # Ties preserve baseline order stably.
        train_order = sorted(
            base_order,
            key=lambda text: (-train_map.get(text, 0), base_order.index(text)),
        )
        all_tied = len(set(train_map.values())) <= 1
        if all_tied:
            tie_groups += 1
        hc = {text: int(heldout_counts.get((ctx, text), 0)) for text in base_order}
        obs = sum(hc.values())
        n_obs_cands = sum(1 for v in hc.values() if v > 0)
        if obs == 0:
            missing_groups += 1
            group_rows.append({
                "id": req["id"], "context": ctx, "input": req["input"],
                "observed": False, "heldoutCounts": hc, "trainCounts": train_map,
                "baselineOrder": base_order, "trainOrder": train_order,
                "allTiedInTrain": all_tied,
            })
            continue
        observed_groups += 1
        total_obs += obs
        if n_obs_cands >= 2:
            both_observed_groups += 1
        base_m = _rank_metrics(base_order, hc)
        train_m = _rank_metrics(train_order, hc)
        group_rows.append({
            "id": req["id"], "context": ctx, "input": req["input"],
            "observed": True, "heldoutCounts": hc, "trainCounts": train_map,
            "baselineOrder": base_order, "trainOrder": train_order,
            "allTiedInTrain": all_tied,
            "baselineMetrics": base_m, "trainMetrics": train_m,
        })

    def summarize_metric(key, which):
        vals = [r[which][key] for r in group_rows if r["observed"]]
        weights = [r["heldoutCounts"] for r in group_rows if r["observed"]]
        macro = (sum(vals) / len(vals)) if vals else None
        if not vals:
            return {"macro": None, "micro": None}
        w_sum = sum(sum(w.values()) for w in weights)
        micro = sum(v * sum(w.values()) for v, w in zip(vals, weights)) / w_sum if w_sum else None
        return {"macro": round(macro, 6), "micro": round(micro, 6)}

    metrics = {
        "split": split_name,
        "baselineOrderSource": baseline_source,
        "totalGroups": len(requests),
        "observedGroups": observed_groups,
        "missingHeldoutGroups": missing_groups,
        "bothCandidatesObservedGroups": both_observed_groups,
        "trainAllTiedGroups": tie_groups,
        "totalHeldoutObservations": total_obs,
        "uniqueContextsInObserved": len({r["context"] for r in group_rows if r["observed"]}),
        "baseline": {k: summarize_metric(k, "baselineMetrics") for k in ("top1Hit", "top1Mass", "mrr", "ndcg")},
        "trainCount": {k: summarize_metric(k, "trainMetrics") for k in ("top1Hit", "top1Mass", "mrr", "ndcg")},
        "bootstrap": {
            "top1Hit": cluster_bootstrap_diff(group_rows, "top1Hit"),
            "mrr": cluster_bootstrap_diff(group_rows, "mrr"),
            "ndcg": cluster_bootstrap_diff(group_rows, "ndcg"),
        },
        "groups": group_rows,
    }
    return metrics


def run_protocol(corpus_path, lock_path, dict_paths, *, min_count=2, normalizer=None,
                 frozen_requests_sha256=None, run_test=False):
    lock = json.loads(lock_path.read_text(encoding="utf-8"))
    tatoeba_lock = lock["tatoeba"]
    corpus_sha = sha256_file(corpus_path)
    if corpus_sha != tatoeba_lock["sha256"]:
        raise ValueError(f"corpus SHA-256 mismatch: {corpus_sha}")
    if normalizer is None:
        from opencc import OpenCC
        normalizer = OpenCC("t2s").convert

    words, word_to_pinyins, dict_hashes = load_dictionary_pinyin(dict_paths)
    split_data = split_corpus(corpus_path, words, normalizer)
    requests = generate_train_requests(split_data["counts"]["train"], word_to_pinyins, min_count=min_count)

    requests_doc = {
        "formatVersion": 1,
        "purpose": "c1-heldout-train-derived-requests",
        "frozenBeforeHeldoutEval": True,
        "splitRule": SPLIT_RULE,
        "contextOverlapPolicy": "allowed-for-generalization; zero-sentence-leakage-enforced",
        "source": {
            "id": scores.CORPUS_SOURCE,
            "file": tatoeba_lock["file"],
            "sha256": corpus_sha,
            "license": tatoeba_lock["license"],
            "minTrainCount": min_count,
        },
        "dictionaryHashes": dict_hashes,
        "generator": {
            "script": "tools/candidate-rerank-eval/heldout_eval.py",
            "scriptSha256": sha256_file(Path(__file__)),
        },
        "requests": requests,
    }
    requests_bytes = (json.dumps(requests_doc, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode("utf-8")
    requests_sha = hashlib.sha256(requests_bytes).hexdigest()

    if frozen_requests_sha256 is not None and requests_sha != frozen_requests_sha256:
        raise ValueError(f"frozen requests SHA mismatch: expected {frozen_requests_sha256}, got {requests_sha}")

    dev_eval = evaluate_split(requests, split_data["counts"]["dev"], split_name="dev")
    test_eval = evaluate_split(requests, split_data["counts"]["test"], split_name="test") if run_test else None

    report = {
        "kind": "offline-heldout-context-eval-protocol",
        "formatVersion": 1,
        "requestsSha256": requests_sha,
        "source": requests_doc["source"],
        "dictionaryHashes": dict_hashes,
        "splitSentences": split_data["splitSentences"],
        "skippedDuplicates": split_data["skippedDuplicates"],
        "skippedUnattributed": split_data["skippedUnattributed"],
        "sentenceLeakageCount": split_data["sentenceLeakageCount"],
        "authorStats": split_data["authorStats"],
        "trainRequestsCount": len(requests),
        "uniqueTrainContexts": len({r["context"] for r in requests}),
        "uniqueTrainInputs": len({r["input"] for r in requests}),
        "devEvaluation": dev_eval,
        "testEvaluation": test_eval,
        "exploratoryOnly": True,
        "sufficientForAcceptance": False,
        "qualityPassed": False,
        "candidateOrderChanged": False,
        "productIntegrated": False,
        "canAdvanceToC1C": False,
    }
    return requests_bytes, report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--corpus", type=Path, required=True)
    parser.add_argument("--lock", type=Path, required=True)
    parser.add_argument("--dict", dest="dicts", type=Path, action="append", required=True)
    parser.add_argument("--min-count", type=int, default=2)
    parser.add_argument("--frozen-requests-sha256", help="Enforce exact frozen request SHA before running")
    parser.add_argument("--run-test", action="store_true", help="Evaluate held-out test split (one-shot after freeze)")
    parser.add_argument("--requests-output", type=Path, required=True)
    parser.add_argument("--report-output", type=Path, required=True)
    args = parser.parse_args()
    try:
        requests_bytes, report = run_protocol(
            args.corpus, args.lock, args.dicts,
            min_count=args.min_count,
            frozen_requests_sha256=args.frozen_requests_sha256,
            run_test=args.run_test,
        )
        with args.requests_output.open("xb") as stream:
            stream.write(requests_bytes)
        with args.report_output.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(report, ensure_ascii=False, indent=2, sort_keys=True) + "\n")
        print(json.dumps({
            "requestsSha256": report["requestsSha256"],
            "sentenceLeakageCount": report["sentenceLeakageCount"],
            "trainRequestsCount": report["trainRequestsCount"],
            "authorStats": report["authorStats"],
            "devObservedGroups": report["devEvaluation"]["observedGroups"],
            "testEvaluated": report["testEvaluation"] is not None,
            "sufficientForAcceptance": report["sufficientForAcceptance"],
            "canAdvanceToC1C": report["canAdvanceToC1C"],
        }, ensure_ascii=False, sort_keys=True))
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"heldout-eval: {error}\n")


if __name__ == "__main__":
    main()
