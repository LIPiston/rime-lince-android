#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Unit tests for the offline C1-B-v2 corpus-derived homophone generator."""

import bz2
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import c1b_v2_corpus_requests as v2
import capture_coverage_android as cap
import context_scores as scores


def make_train_sentence(target_text):
    """Find a synthetic prefix so sha256(sentence)[:8] % 100 >= 20."""
    for i in range(500):
        candidate = f"第{i}句{target_text}"
        digest = hashlib.sha256(candidate.encode("utf-8")).hexdigest()
        if int(digest[:8], 16) % 100 >= 20:
            return candidate
    raise AssertionError("could not find train-bucket sentence")


class C1BV2CorpusRequestsTest(unittest.TestCase):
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

    def test_build_train_counts_isolates_unattributed_and_groups_homophones(self):
        # Context "明天" must fall in context_bucket >= 20; verify dynamically.
        ctx = "明天"
        self.assertGreaterEqual(v2.context_bucket(ctx), 20, "pick a context in train bucket")
        s1 = make_train_sentence(f"{ctx}会来。")
        s2 = make_train_sentence(f"{ctx}会来！")
        s3 = make_train_sentence(f"{ctx}回来。")
        s4 = make_train_sentence(f"{ctx}回来？")
        lines = [
            f"1\tcmn\t{s1}\tauthor1\t2026-01-01\t2026-01-01",
            f"2\tcmn\t{s2}\tauthor2\t2026-01-01\t2026-01-01",
            f"3\tcmn\t{s3}\tauthor3\t2026-01-01\t2026-01-01",
            f"4\tcmn\t{s4}\tauthor4\t2026-01-01\t2026-01-01",
            f"5\tcmn\t{ctx}回来\t\\N\t2026-01-01\t2026-01-01",
            f"6\teng\t{ctx} hello\tauthor5\t2026-01-01\t2026-01-01",
        ]
        dict_path = self.root / "base.dict.yaml"
        dict_path.write_text("明天\tming tian\t1\n会来\thui lai\t1\n回来\thui lai\t1\n", encoding="utf-8")
        words, word_to_pinyins, hashes = v2.load_dictionary_pinyin([dict_path])
        self.assertIn("base.dict.yaml", hashes)

        corpus_path = self.write_corpus(lines)
        stats = v2.build_train_counts(corpus_path, words, lambda x: x, min_count=2)
        self.assertEqual(1, stats["skippedUnattributed"])
        self.assertEqual(2, stats["counts"][(ctx, "会来")])
        self.assertEqual(2, stats["counts"][(ctx, "回来")])

        requests = v2.group_homophones(stats["counts"], word_to_pinyins)
        matched = [r for r in requests if r["context"] == ctx]
        self.assertEqual(1, len(matched))
        req = matched[0]
        self.assertEqual(ctx, req["context"])
        self.assertEqual("huilai", req["input"])
        self.assertEqual(["会来", "回来"], [c["text"] for c in req["expectedCandidates"]])

    def test_top4_comparison_and_strict_coverage_join(self):
        requests = [{
            "id": "c1bv2-001",
            "context": "明天",
            "input": "huilai",
            "coverageCaseId": "c1bv2-001",
            "expectedCandidates": [
                {"text": "会来", "clippedSentenceCount": 10},
                {"text": "回来", "clippedSentenceCount": 2},
            ],
        }]
        top4_entries = {
            "明天": [
                {"candidate": "会来", "weight": 10, "sources": [scores.CORPUS_SOURCE]},
                {"candidate": "去", "weight": 9, "sources": [scores.CORPUS_SOURCE]},
            ]
        }
        self.assertEqual(0, v2.count_top4_surviving_groups(requests, top4_entries))
        top4_entries["明天"].append({"candidate": "回来", "weight": 2, "sources": [scores.CORPUS_SOURCE]})
        self.assertEqual(1, v2.count_top4_surviving_groups(requests, top4_entries))

        # Without coverage report: strictly unverified and 0 comparable groups.
        m_none, _ = v2.join_coverage(requests, None)
        self.assertEqual(0, m_none["coverageCasesMatched"])
        self.assertEqual(1, m_none["coverageCasesMissing"])
        self.assertEqual(0, m_none["comparableCandidateGroups"])

        # With partial coverage: still 0 comparable groups.
        partial_cov = {
            "formatVersion": 1,
            "casesDetail": [{
                "id": "c1bv2-001", "input": "huilai", "status": "ok",
                "rows": [
                    {"realText": "会来", "kind": "complete", "oracleStatus": "verified-complete",
                     "probeStart": 0, "probeEnd": 6},
                    {"realText": "回来", "kind": "prefix", "oracleStatus": "verified-partial",
                     "probeStart": 0, "probeEnd": 3},
                ],
            }],
        }
        m_partial, _ = v2.join_coverage(requests, partial_cov)
        self.assertEqual(1, m_partial["completeCoverageCandidates"])
        self.assertEqual(1, m_partial["inputCoverageUnknownCandidates"])
        self.assertEqual(0, m_partial["comparableCandidateGroups"])

        # With both verified-complete: comparable group counted.
        full_cov = {
            "formatVersion": 1,
            "casesDetail": [{
                "id": "c1bv2-001", "input": "huilai", "status": "ok",
                "rows": [
                    {"realText": "会来", "kind": "complete", "oracleStatus": "verified-complete",
                     "probeStart": 0, "probeEnd": 6},
                    {"realText": "回来", "kind": "complete", "oracleStatus": "verified-complete",
                     "probeStart": 0, "probeEnd": 6},
                ],
            }],
        }
        m_full, _ = v2.join_coverage(requests, full_cov)
        self.assertEqual(2, m_full["completeCoverageCandidates"])
        self.assertEqual(1, m_full["comparableCandidateGroups"])

    def test_build_injected_spec_validates_frozen_v2_requests(self):
        path = self.root / "v2.json"
        doc = {
            "formatVersion": 1,
            "purpose": "c1b-v2-corpus-homophone-requests",
            "frozenBeforeMenuAudit": True,
            "source": {"id": scores.CORPUS_SOURCE},
            "generator": {"scriptSha256": "abc123"},
            "requests": [
                {"id": "c1bv2-001", "input": "shuota", "kind": "corpus-homophone", "split": "train-offline-audit"},
                {"id": "c1bv2-002", "input": "huilai", "kind": "corpus-homophone", "split": "train-offline-audit"},
            ],
        }
        path.write_text(json.dumps(doc), encoding="utf-8")
        spec = cap.build_injected_spec(path)
        self.assertEqual(2, spec["count"])
        self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), spec["datasetSha256"])
        self.assertEqual("c1bv2-001,shuota,corpus-homophone,train-offline-audit;c1bv2-002,huilai,corpus-homophone,train-offline-audit", spec["spec"])

        doc["frozenBeforeMenuAudit"] = False
        path.write_text(json.dumps(doc), encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "unsupported frozen"):
            cap.build_injected_spec(path)


if __name__ == "__main__":
    unittest.main()
