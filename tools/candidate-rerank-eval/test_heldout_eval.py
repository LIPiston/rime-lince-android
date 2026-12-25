#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Unit tests for the offline held-out train/dev/test evaluation protocol."""

import bz2
from collections import Counter
import hashlib
from pathlib import Path
import tempfile
import unittest

import heldout_eval as ho


def find_bucket_sentence(target_text, predicate):
    for i in range(2000):
        candidate = f"例{i}{target_text}"
        digest = hashlib.sha256(candidate.encode("utf-8")).hexdigest()
        bucket = int(digest[:8], 16) % 100
        if predicate(bucket):
            return candidate
    raise AssertionError("could not find sentence matching bucket predicate")


class HeldoutEvalTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write_corpus(self, lines):
        path = self.root / "corpus.tsv.bz2"
        with bz2.open(path, "wt", encoding="utf-8") as stream:
            for line in lines:
                stream.write(line + "\n")
        return path

    def test_split_isolation_dedup_and_author_overlap(self):
        s_train1 = find_bucket_sentence("明天会来。", lambda b: b >= 20)
        s_train2 = find_bucket_sentence("明天会来！", lambda b: b >= 20)
        s_train3 = find_bucket_sentence("明天回来。", lambda b: b >= 20)
        s_train4 = find_bucket_sentence("明天回来！", lambda b: b >= 20)
        s_dev = find_bucket_sentence("明天会来？", lambda b: 10 <= b < 20)
        s_test = find_bucket_sentence("明天回来？", lambda b: b < 10)
        lines = [
            f"1\tcmn\t{s_train1}\tauthorA\t2026-01-01\t2026-01-01",
            f"2\tcmn\t{s_train1}\tauthorB\t2026-01-01\t2026-01-01",  # duplicate text
            f"3\tcmn\t{s_train2}\tauthorA\t2026-01-01\t2026-01-01",
            f"4\tcmn\t{s_train3}\tauthorA\t2026-01-01\t2026-01-01",
            f"5\tcmn\t{s_train4}\tauthorC\t2026-01-01\t2026-01-01",
            f"6\tcmn\t{s_dev}\tauthorA\t2026-01-01\t2026-01-01",
            f"7\tcmn\t{s_test}\tauthorA\t2026-01-01\t2026-01-01",
            f"8\tcmn\t{s_test}\t\\N\t2026-01-01\t2026-01-01",  # unattributed
        ]
        dict_path = self.root / "base.dict.yaml"
        dict_path.write_text("明天\tming tian\t1\n会来\thui lai\t1\n回来\thui lai\t1\n", encoding="utf-8")
        words, word_to_pinyins, _ = ho.load_dictionary_pinyin([dict_path])
        data = ho.split_corpus(self.write_corpus(lines), words, lambda x: x)

        self.assertEqual(0, data["sentenceLeakageCount"])
        self.assertEqual(1, data["skippedDuplicates"])
        self.assertEqual(1, data["skippedUnattributed"])
        self.assertEqual(1, data["authorStats"]["trainDevOverlap"])
        self.assertEqual(1, data["authorStats"]["trainTestOverlap"])

        reqs = ho.generate_train_requests(data["counts"]["train"], word_to_pinyins, min_count=2)
        matched = [r for r in reqs if r["context"] == "明天"]
        self.assertEqual(1, len(matched))
        self.assertEqual("huilai", matched[0]["input"])
        self.assertEqual(2, len(matched[0]["candidates"]))

    def test_missing_heldout_and_tie_preservation(self):
        reqs = [
            {
                "id": "ho-001", "context": "明天", "input": "huilai",
                "candidates": [{"text": "会来", "trainCount": 10}, {"text": "回来", "trainCount": 2}],
            },
            {
                "id": "ho-002", "context": "昨天", "input": "huilai",
                "candidates": [{"text": "会来", "trainCount": 5}, {"text": "回来", "trainCount": 5}],
            },
        ]
        # Baseline puts 回来 before 会来; train prefers 会来 for ho-001 and ties for ho-002.
        heldout = Counter({("明天", "会来"): 3, ("明天", "回来"): 1})
        rime_orders = {"ho-001": ["回来", "会来"], "ho-002": ["回来", "会来"]}
        ev = ho.evaluate_split(reqs, heldout, split_name="test", rime_orders=rime_orders)
        self.assertEqual(1, ev["observedGroups"])
        self.assertEqual(1, ev["missingHeldoutGroups"])
        self.assertEqual(1, ev["trainAllTiedGroups"])
        self.assertEqual(1.0, ev["trainCount"]["top1Hit"]["macro"])
        self.assertEqual(0.0, ev["baseline"]["top1Hit"]["macro"])
        self.assertEqual(["回来", "会来"], ev["groups"][1]["trainOrder"])
        self.assertIsNone(ev["bootstrap"]["top1Hit"]["interval95"])

    def test_bootstrap_requires_thirty_independent_contexts(self):
        rows = []
        for i in range(30):
            rows.append({
                "context": f"ctx-{i}", "observed": True,
                "trainMetrics": {"top1Hit": 1.0}, "baselineMetrics": {"top1Hit": 0.0},
            })
        result = ho.cluster_bootstrap_diff(rows, "top1Hit", iterations=200, seed=7)
        self.assertEqual(30, result["independentUnits"])
        self.assertEqual([1.0, 1.0], result["interval95"])

        under = ho.cluster_bootstrap_diff(rows[:29], "top1Hit", iterations=200, seed=7)
        self.assertIsNone(under["interval95"])
        self.assertIn("insufficient", under["reason"])

    def test_bootstrap_equal_weights_unequal_context_clusters(self):
        # One huge context has 20 groups with delta=-1.0; 29 single-group contexts
        # have delta=+1.0. Equal-weight context mean is (29 - 1) / 30 = +0.9333,
        # whereas expanding groups would yield (29 - 20) / 49 = +0.1837.
        rows = [
            {
                "context": "big-ctx", "observed": True,
                "trainMetrics": {"top1Hit": 0.0}, "baselineMetrics": {"top1Hit": 1.0},
            }
            for _ in range(20)
        ] + [
            {
                "context": f"ctx-{i}", "observed": True,
                "trainMetrics": {"top1Hit": 1.0}, "baselineMetrics": {"top1Hit": 0.0},
            }
            for i in range(29)
        ]
        result = ho.cluster_bootstrap_diff(rows, "top1Hit", iterations=400, seed=11)
        self.assertEqual("equal-weight-context-mean-paired-delta", result["estimand"])
        self.assertEqual(30, result["independentUnits"])
        lo, hi = result["interval95"]
        # Under equal-weight context resampling, even worst-case 2.5th percentile
        # stays well above the expanded-group mean (+0.1837).
        self.assertGreater(lo, 0.7)
        self.assertLessEqual(hi, 1.0)


if __name__ == "__main__":
    unittest.main()
