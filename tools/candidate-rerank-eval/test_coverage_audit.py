#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Check that the coverage report never counts unknown or contradicted rows as proof."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import coverage_audit


def header(key, value):
    return f"{key}={coverage_audit.encode_field(value)}"


def _opt(value):
    return "" if value is None else str(value)


def row(real_index, kind, real_text, oracle_status, *, probe_index=-1,
        probe_start=0, probe_end=0, probe_weight=0.0, reason="", commit="", remaining=""):
    return "\t".join([
        "R", str(real_index), kind, coverage_audit.encode_field(real_text), "",
        str(probe_index), _opt(probe_start), _opt(probe_end), _opt(probe_weight),
        "", oracle_status, coverage_audit.encode_field(commit),
        coverage_audit.encode_field(remaining), coverage_audit.encode_field(reason),
    ])


def case(case_id, schema, rows, *, status="ok", headers=None, input_text="numenhao"):
    extra = {
        "status": status, "reason": "ok", "realRows": str(len(rows)),
        "realScanned": str(len(rows)), "realTruncated": "0",
        "probeScanned": "1", "probeTruncated": "0", "oracleScanned": "1",
        "oracleTruncated": "0", "probeOptionParity": "1", "oracleOptionParity": "1",
        "oracleFilterOff": "1", "sessionUnchanged": "1", "commitConserved": "1",
        "realVsProbeMenuDiff": "0", "realVsOracleMenuDiff": "0",
    }
    extra.update(headers or {})
    lines = [f"#CASE\t{case_id}\t{input_text}\ttarget\tdevelopment\t{schema}", "COV1"]
    lines += [header(key, value) for key, value in extra.items()]
    lines += rows
    return lines


def stream(*blocks):
    lines = ["C1A\tformat=1\tdatasetId=fixture\tdatasetSha256=" + "0" * 64]
    for block in blocks:
        lines.extend(block)
    lines.append("SUMMARY\tcases=2\trows=4\tcases=2\trows=4")
    return lines


class CoverageAuditTest(unittest.TestCase):
    def test_full_coverage_requires_oracle_verification(self):
        data = stream(case("a", "lince", [
            row(0, "complete", "你好", "verified-complete", probe_index=0,
                probe_start=0, probe_end=8, probe_weight=-2.0, commit="你好"),
            row(1, "complete", "你好吗", "verified-partial", probe_index=1,
                probe_start=0, probe_end=8, probe_weight=-3.0, commit="你好", remaining="m"),
            row(2, "complete", "未知", "unknown-truncated", probe_index=2,
                probe_start=0, probe_end=8, probe_weight=-1.0),
        ]))
        report = coverage_audit.report(data)
        bucket = report["bySchema"]["lince"]
        self.assertEqual(3, bucket["full"])
        self.assertEqual(1, bucket["fullVerified"])
        self.assertEqual(1, bucket["fullContradictedCount"])
        self.assertEqual(1, bucket["fullUnobservableCount"])
        self.assertEqual(0, bucket["partial"])
        self.assertEqual(0, bucket["unknown"])
        self.assertEqual(3, len(report["casesDetail"][0]["rows"]))
        self.assertEqual(1, bucket["fullFalsePositiveCount"])
        self.assertEqual(1, bucket["unobservableCount"])

    def test_prefix_and_full_conflicts_are_reported_not_hidden(self):
        data = stream(case("a", "double_pinyin", [
            row(0, "prefix", "你们", "verified-complete", probe_index=0, probe_end=7),
            row(1, "prefix", "你们好", "verified-partial", probe_index=1, probe_end=7, remaining="a"),
            row(2, "complete", "你们好", "verified-complete", probe_index=2, probe_end=8, commit="你们好"),
        ]))
        bucket = coverage_audit.report(data)["bySchema"]["double_pinyin"]
        self.assertEqual(1, bucket["partialContradictedCount"])
        self.assertEqual(1, bucket["partialVerified"])
        self.assertEqual(1, bucket["fullVerified"])

    def test_duplicate_and_missing_metadata_are_not_full(self):
        data = stream(case("a", "double_pinyin_flypy", [
            row(0, "duplicate", "重复", "ambiguous-oracle"),
            row(1, "missing-metadata", "无元数据", "verified-complete", probe_index=1),
            row(2, "invalid-metadata", "坏元数据", "unknown-truncated", probe_index=2),
            row(3, "missing", "缺失", "missing-oracle"),
        ]))
        bucket = coverage_audit.report(data)["bySchema"]["double_pinyin_flypy"]
        self.assertEqual(0, bucket["full"])
        self.assertEqual(0, bucket["partial"])
        self.assertEqual(0, bucket["unknownKindCount"])

    def test_session_and_option_violations_are_explicit(self):
        data = stream(case("a", "lince", [
            row(0, "complete", "你好", "verified-complete", probe_index=0, probe_end=8, commit="你好"),
        ], headers={"sessionUnchanged": "0", "probeOptionParity": "0", "commitConserved": "0"}))
        report = coverage_audit.report(data)
        self.assertFalse(report["bySchema"]["lince"]["sessionUnchanged"])
        self.assertFalse(report["bySchema"]["lince"]["commitConserved"])
        self.assertFalse(report["bySchema"]["lince"]["optionParity"])
        self.assertEqual({"session-changed", "commit-not-conserved", "probe-option-parity"},
                         {item["kind"] for item in report["violations"]})

    def test_unsupported_schemas_are_preserved(self):
        data = stream(case("a", "lince", [row(0, "missing", "缺失", "missing-oracle")]),
                      ["#UNSUPPORTED\tschema=lince_14\tinput=ni"])
        report = coverage_audit.report(data)
        self.assertEqual([{"schema": "lince_14", "input": "ni"}], report["unsupported"])
        data = stream(case("a", "lince", [row(0, "missing", "缺失", "missing-oracle")]),
                      ["#UNSUPPORTED\tschema=lince_14\tinput=ni", "COV1",
                       "status=unsupported", "reason=schema", "realRows=0"])
        self.assertEqual([{"schema": "lince_14", "input": "ni"}],
                         coverage_audit.report(data)["unsupported"])
        bad = stream(case("a", "lince", [row(0, "missing", "缺失", "missing-oracle")]),
                     ["#UNSUPPORTED\tschema=lince_14\tinput=ni", "COV1",
                      row(0, "complete", "你", "verified-complete", probe_index=0,
                          probe_end=2)])
        with self.assertRaises(coverage_audit.CoverageAuditError):
            coverage_audit.report(bad)

    def test_gate_block_is_skipped_without_inventing_rows(self):
        data = stream(["#GATE\tdisabled", "COV1", "status=unavailable", "reason=diagnostic-disabled",
                       "realRows=0", "sessionUnchanged=1", "commitConserved=1"],
                      case("a", "lince", [row(0, "complete", "你好", "verified-complete",
                                              probe_index=0, probe_end=8)]))
        report = coverage_audit.report(data)
        self.assertEqual(1, report["cases"])
        self.assertEqual(1, report["bySchema"]["lince"]["rows"])
        with self.assertRaises(coverage_audit.CoverageAuditError):
            coverage_audit.report(["#GATE\tenabled", "COV1", "status=ok"])

    def test_dataset_hash_is_checked(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        seed = Path(temporary.name) / "seed.json"
        seed.write_text('{"cases": []}')
        data = stream(case("a", "lince", [row(0, "complete", "你好", "verified-complete",
                                                probe_index=0, probe_end=8)]))
        with self.assertRaises(coverage_audit.CoverageAuditError):
            coverage_audit.report(data, seed)
        data[0] = ("C1A\tformat=1\tdatasetId=fixture\tdatasetSha256=" +
                   hashlib.sha256(seed.read_bytes()).hexdigest())
        self.assertEqual("fixture", coverage_audit.report(data, seed)["datasetId"])

    def test_malformed_rows_are_rejected(self):
        data = stream(case("a", "lince", [row(0, "unknown-kind", "你好", "verified-complete")]))
        with self.assertRaises(coverage_audit.CoverageAuditError):
            coverage_audit.report(data)
        data = stream(case("a", "lince", [row(1, "complete", "你好", "verified-complete",
                                                probe_index=0, probe_end=8)]))
        with self.assertRaises(coverage_audit.CoverageAuditError):
            coverage_audit.report(data)

    def test_blank_metadata_is_unknown_not_complete(self):
        data = stream(case("a", "lince", [
            row(0, "truncated-unknown", "未知", "unknown-truncated", reason="probe-truncated"),
            row(1, "missing", "缺失", "missing-oracle", probe_index=-1,
                probe_start=None, probe_end=None, probe_weight=None, reason="not-in-probe"),
        ]))
        bucket = coverage_audit.report(data)["bySchema"]["lince"]
        self.assertEqual(1, bucket["unknown"])
        self.assertEqual(1, bucket["kindCounts"].get("missing", 0))
        self.assertEqual(0, bucket["full"])
        bad_rows = [
            row(0, "complete", "你好", "verified-complete", probe_index=0,
                probe_start=None, probe_end=None, probe_weight=None),
            row(0, "complete", "你好", "verified-complete", probe_index=0,
                probe_start=0, probe_end=5, probe_weight=float("nan")),
            row(0, "prefix", "你", "verified-partial", probe_index=0,
                probe_start=0, probe_end=8, probe_weight=-1.0),
        ]
        for bad in bad_rows:
            with self.assertRaises(coverage_audit.CoverageAuditError):
                coverage_audit.report(stream(case("a", "lince", [bad])))

    def test_escaped_text_round_trips(self):
        text = "a\tb\\c\nd"
        data = stream(case("a", "lince", [row(0, "complete", text, "verified-complete",
                                                probe_index=0, probe_end=8)]))
        parsed = coverage_audit.parse_lines(data)
        self.assertEqual(text, parsed["cases"][0]["rows"][0]["realText"])


if __name__ == "__main__":
    unittest.main()
