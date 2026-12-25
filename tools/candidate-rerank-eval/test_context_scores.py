#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Check count provenance, missing evidence and preservation of candidate identity."""

import copy
import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import context_scores as scores
import evaluate


def entry(word, weight, *sources):
    return {"candidate": word, "weight": weight, "sources": list(sources or [scores.CORPUS_SOURCE])}


def request(context="天气", allowed=True, **overrides):
    return {"id": "synthetic-1", "allowed": allowed, "context": context,
            "candidates": [{"text": "很差", "nativeIndex": 8},
                           {"text": "很好", "nativeIndex": 2},
                           {"text": "未知", "nativeIndex": 5}], **overrides}


class ContextScoresTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.bundle = Path(temporary.name)
        corpus = {"purpose": "experimental-public-corpus", "license": "CC-BY-2.0-FR"}
        self.manifest = {
            "format": 1, "kind": "rime-static-prediction",
            "parameters": {"top_k": 4, "deduplicate": "max-weight"},
            "corpus_build": {"parameters": {"min_count_sentences": 2}},
            "sources": {scores.CORPUS_SOURCE: corpus, "manual": {}, "generic": {}}, "files": {},
        }
        self.entries = {
            "天气": [entry("很好", 12.0), entry("很差", 3.0)],
            "手工": [entry("很好", 900000, "manual")],
            "混合": [entry("很好", 5), entry("很差", 900000, "manual")],
            "混源": [entry("很好", 900000, scores.CORPUS_SOURCE, "manual")],
            "$": [entry("的", 4, "generic")],
        }
        self.write_file("sources.json", json.dumps({"sources": {scores.CORPUS_SOURCE: corpus}}).encode())
        self.write_file("attribution.tsv.bz2", b"synthetic attribution fixture")
        self.write_file("Tatoeba-NOTICE.txt", b"synthetic source notice fixture")
        self.save_entries()

    def write_file(self, name, data):
        (self.bundle / name).write_bytes(data)
        self.manifest["files"][name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}

    def save_entries(self):
        self.write_file("entries.json", json.dumps(self.entries, ensure_ascii=False).encode())
        (self.bundle / "manifest.json").write_text(json.dumps(self.manifest))

    def test_scores_preserve_original_order_identity_and_missing_values(self):
        original = request()
        saved = copy.deepcopy(original)
        result = scores.ContextCountSource(self.bundle).score(original)
        self.assertEqual([8, 2, 5], [row["nativeIndex"] for row in result["scores"]])
        self.assertEqual([3, 12, None], [row["clippedSentenceCount"] for row in result["scores"]])
        self.assertEqual((2, 1), (result["scoredCandidates"], result["missingCandidates"]))
        self.assertEqual(saved, original)

    def test_audit_excludes_manual_mixed_and_generic_groups(self):
        source = scores.ContextCountSource(self.bundle)
        self.assertEqual({"天气"}, set(source.groups))
        self.assertEqual(2, source.audit["counts"]["mixedContexts"])
        for context, reason in (("手工", "excluded-manual"), ("混合", "excluded-mixed"),
                                ("混源", "excluded-mixed"), ("$", "invalid-context")):
            with self.subTest(context=context):
                result = source.score(request(context))
                self.assertEqual(reason, result["reason"])
                self.assertEqual(0, result["scoredCandidates"])

    def test_privacy_denial_and_missing_permission_produce_no_counts(self):
        source = scores.ContextCountSource(self.bundle)
        for value in (request(allowed=False), {k: v for k, v in request().items() if k != "allowed"}):
            result = source.score(value)
            self.assertEqual("privacy-denied", result["reason"])
            self.assertTrue(all(row["clippedSentenceCount"] is None for row in result["scores"]))

    def test_context_must_match_exactly_without_unreviewed_suffix_fallback(self):
        source = scores.ContextCountSource(self.bundle)
        for context in ("今天的天气", "未知", "天气。", "", "天" * 17, None, 42):
            with self.subTest(context=context):
                self.assertEqual(0, source.score(request(context))["scoredCandidates"])

    def test_tied_counts_do_not_invent_a_ranking(self):
        self.entries["天气"] = [entry("很好", 3), entry("很差", 3)]
        self.save_entries()
        result = scores.ContextCountSource(self.bundle).score(request())
        self.assertEqual([8, 2, 5], [row["nativeIndex"] for row in result["scores"]])
        self.assertNotIn("proposedOrder", result)

    def test_source_data_and_attribution_integrity_are_checked(self):
        for name in self.manifest["files"]:
            with self.subTest(name=name):
                path = self.bundle / name
                original = path.read_bytes()
                path.write_bytes(original + b"tampered")
                with self.assertRaisesRegex(ValueError, "integrity mismatch"):
                    scores.ContextCountSource(self.bundle)
                path.write_bytes(original)

    def test_corpus_source_cannot_relabel_manual_weights_as_counts(self):
        for weight in (1, 2.5, 900000, True, float("nan"), float("inf")):
            with self.subTest(weight=weight):
                self.entries["天气"][0]["weight"] = weight
                self.save_entries()
                with self.assertRaises(ValueError):
                    scores.ContextCountSource(self.bundle)

    def test_provenance_purpose_and_contract_are_checked(self):
        self.manifest["sources"][scores.CORPUS_SOURCE]["purpose"] = "manual"
        self.save_entries()
        with self.assertRaisesRegex(ValueError, "provenance mismatch"):
            scores.ContextCountSource(self.bundle)
        self.manifest["parameters"]["top_k"] = 32
        self.save_entries()
        with self.assertRaisesRegex(ValueError, "unsupported"):
            scores.ContextCountSource(self.bundle)

    def test_duplicate_source_candidates_and_json_keys_are_rejected(self):
        self.entries["天气"].append(entry("很好", 4))
        self.save_entries()
        with self.assertRaises(ValueError):
            scores.ContextCountSource(self.bundle)
        with self.assertRaisesRegex(ValueError, "duplicate JSON key"):
            scores.read_json(b'{"context": "first", "context": "second"}')

    def test_candidate_bounds_and_native_identity_are_checked(self):
        source = scores.ContextCountSource(self.bundle)
        for candidates in ([{"text": "很好", "nativeIndex": 1}] * 2,
                           [{"text": "很好", "nativeIndex": -1}],
                           [{"text": "很好", "nativeIndex": True}],
                           [{"text": "很好", "nativeIndex": i} for i in range(33)]):
            with self.subTest(candidates=candidates):
                with self.assertRaises(ValueError):
                    source.score(request(candidates=candidates))

    def test_only_synthetic_development_request_documents_are_accepted(self):
        for value in ({}, {"purpose": "validation", "requests": [request()]},
                      {"purpose": "synthetic-development", "requests": []},
                      {"purpose": "synthetic-development", "requests": [request(), request()]}):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    scores.audit(self.bundle, value)

    def test_score_audit_cannot_be_used_as_a_real_candidate_capture(self):
        report = scores.audit(self.bundle, {"purpose": "synthetic-development", "requests": [request()]})
        for field in ("candidateOrderChanged", "nativeCoverageVerified", "qualityEvaluated"):
            self.assertIs(False, report[field])
        with self.assertRaises(evaluate.CaptureError):
            evaluate.load_capture_object(report)


if __name__ == "__main__":
    unittest.main()
