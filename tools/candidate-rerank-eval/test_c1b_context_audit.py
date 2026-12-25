#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Check the offline C1-B report joins coverage and counts without inventing evidence."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import c1b_context_audit as c1b
import context_scores as scores


def entry(word, weight, *sources):
    return {"candidate": word, "weight": weight, "sources": list(sources or [scores.CORPUS_SOURCE])}


def snapshot(candidates):
    return {"generation": 1, "revision": 1, "candidateVersion": 1,
            "schema": "lince", "candidates": candidates}


def request(context="天气", candidates=None, allowed=True, case_id="case-1"):
    return {"id": "req-1", "kind": "target", "input": "tianqi", "allowed": allowed,
            "context": context, "coverageCaseId": case_id,
            "snapshot": snapshot(candidates if candidates is not None else [
                {"nativeIndex": 8, "text": "很差"},
                {"nativeIndex": 2, "text": "很好"},
            ])}


class C1BContextAuditTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.bundle = self.root / "bundle"
        self.bundle.mkdir()
        corpus = {"purpose": "experimental-public-corpus", "license": "CC-BY-2.0-FR"}
        self.manifest = {
            "format": 1, "kind": "rime-static-prediction",
            "parameters": {"top_k": 4, "deduplicate": "max-weight"},
            "corpus_build": {"parameters": {"min_count_sentences": 2}},
            "sources": {scores.CORPUS_SOURCE: corpus, "manual": {}}, "files": {},
        }
        self.write_file("sources.json", json.dumps({"sources": {scores.CORPUS_SOURCE: corpus}}).encode())
        self.write_file("attribution.tsv.bz2", b"synthetic attribution fixture")
        self.write_file("Tatoeba-NOTICE.txt", b"synthetic source notice fixture")
        self.write_entries({"天气": [entry("很好", 12.0), entry("很差", 3.0)],
                            "手工": [entry("很好", 900000, "manual")]})
        self.requests = self.write_requests([request()])
        self.coverage = self.write_coverage([
            self.row(8, "很差", "complete", "verified-complete", 6),
            self.row(2, "很好", "complete", "verified-complete", 6),
        ])

    def write_file(self, name, data):
        (self.bundle / name).write_bytes(data)
        self.manifest["files"][name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}

    def write_entries(self, entries):
        self.write_file("entries.json", json.dumps(entries, ensure_ascii=False).encode())
        (self.bundle / "manifest.json").write_text(json.dumps(self.manifest))

    def write_requests(self, requests):
        path = self.root / "requests.json"
        path.write_text(json.dumps({
            "formatVersion": 1,
            "purpose": "c1b-prefixed-natural-development",
            "frozenBeforeScoring": True,
            "requests": requests,
        }, ensure_ascii=False))
        return path

    def row(self, index, text, kind, oracle, end):
        return {"realIndex": index, "realText": text, "kind": kind,
                "oracleStatus": oracle, "probeStart": 0, "probeEnd": end}

    def write_coverage(self, rows):
        path = self.root / "coverage.json"
        path.write_text(json.dumps({
            "formatVersion": 1, "datasetId": "test", "datasetSha256": "test",
            "casesDetail": [{"id": "case-1", "input": "tianqi", "schema": "lince",
                             "status": "ok", "rows": rows}],
        }))
        return path

    def test_two_complete_covered_counted_candidates_form_a_group(self):
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        metrics = report["metrics"]
        self.assertEqual(1, metrics["naturalContextGroups"])
        self.assertEqual(1, metrics["sameSourceCorpusGroups"])
        self.assertEqual(2, metrics["completeCoverageCandidates"])
        self.assertEqual(2, metrics["countHits"])
        self.assertEqual(2, metrics["qualifyingCandidates"])
        self.assertEqual(1, metrics["comparableCandidateGroups"])
        self.assertEqual(1, metrics["fullyComparableCandidateGroups"])
        self.assertEqual(1, metrics["shadowAppliedGroups"])
        self.assertTrue(report["threshold"]["passed"])
        self.assertFalse(report["blocking"]["dataInsufficient"])
        self.assertFalse(report["blocking"]["canAdvanceToC1C"])
        self.assertFalse(report["candidateOrderChanged"])
        self.assertFalse(report["productIntegrated"])
        self.assertEqual(8, report["groups"][0]["shadow"]["identity"]["candidates"][0]["nativeIndex"])

    def test_prefix_or_unverified_coverage_cannot_be_counted_as_complete(self):
        self.coverage = self.write_coverage([
            self.row(8, "很差", "prefix", "verified-partial", 4),
            self.row(2, "很好", "complete", "verified-complete", 6),
        ])
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        metrics = report["metrics"]
        self.assertEqual(1, metrics["completeCoverageCandidates"])
        self.assertEqual(1, metrics["inputCoverageUnknownCandidates"])
        self.assertEqual(0, metrics["comparableCandidateGroups"])
        self.assertTrue(report["blocking"]["dataInsufficient"])
        self.assertFalse(report["blocking"]["canAdvanceToC1C"])
        self.assertEqual(2, metrics["countHits"])

    def test_candidate_identity_mismatch_does_not_borrow_coverage(self):
        self.coverage = self.write_coverage([
            self.row(8, "其他", "complete", "verified-complete", 6),
            self.row(2, "很好", "complete", "verified-complete", 6),
        ])
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        self.assertEqual(1, report["metrics"]["completeCoverageCandidates"])
        self.assertEqual(0, report["metrics"]["comparableCandidateGroups"])
        self.assertTrue(report["blocking"]["dataInsufficient"])

    def test_missing_count_stays_unknown_and_blocks_comparison(self):
        self.requests = self.write_requests([request(candidates=[
            {"nativeIndex": 8, "text": "很差"},
            {"nativeIndex": 5, "text": "未知"},
        ])])
        self.coverage = self.write_coverage([
            self.row(8, "很差", "complete", "verified-complete", 6),
            self.row(5, "未知", "complete", "verified-complete", 6),
        ])
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        metrics = report["metrics"]
        self.assertEqual(1, metrics["countHits"])
        self.assertEqual(1, metrics["missingCountCandidates"])
        self.assertEqual(2, metrics["completeCoverageCandidates"])
        self.assertEqual(1, metrics["qualifyingCandidates"])
        self.assertEqual(0, metrics["comparableCandidateGroups"])
        self.assertTrue(report["blocking"]["dataInsufficient"])

    def test_privacy_and_source_exclusion_are_reported_without_counts(self):
        self.requests = self.write_requests([
            request(allowed=False),
            {**request(context="手工"), "id": "req-2"},
        ])
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        metrics = report["metrics"]
        self.assertEqual(1, metrics["privacyDeniedGroups"])
        self.assertEqual(2, metrics["privacyDeniedCandidates"])
        self.assertEqual(1, metrics["sourceExcludedGroups"])
        self.assertEqual(2, metrics["sourceExcludedCandidates"])
        self.assertEqual(0, metrics["countHits"])
        self.assertEqual(0, metrics["comparableCandidateGroups"])
        self.assertEqual(4, metrics["completeCoverageCandidates"])
        self.assertTrue(report["blocking"]["dataInsufficient"])

    def test_unfrozen_request_document_is_rejected(self):
        document = json.loads(self.requests.read_text())
        document["frozenBeforeScoring"] = False
        self.requests.write_text(json.dumps(document))
        with self.assertRaisesRegex(ValueError, "pre-fixed"):
            c1b.audit(self.bundle, self.requests, self.coverage)

    def test_privacy_denied_request_is_also_denied_at_apply_gate(self):
        self.requests = self.write_requests([request(allowed=False)])
        report = c1b.audit(self.bundle, self.requests, self.coverage)
        shadow = report["groups"][0]["shadow"]
        self.assertFalse(shadow["decisionApplied"])
        self.assertEqual("privacy-denied", shadow["decisionReason"])
        self.assertFalse(shadow["decisionOrderChanged"])


if __name__ == "__main__":
    unittest.main()
