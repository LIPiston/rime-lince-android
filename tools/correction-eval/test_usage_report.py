# SPDX-License-Identifier: LGPL-2.1-or-later
"""Tests for read-only correction usage diagnostics (no private samples)."""
import contextlib
import copy
import hashlib
import io
import json
import re
import tempfile
import unittest
from pathlib import Path

import usage_report as report


def sample(**changes):
    row = {
        "schema": "lince",
        "rawPinyin": "qzxqqq",
        "chosenText": "龘",
        "correctedPinyin": "qzxq",
        "candidateIndex": 0,
        "selectionMethod": "candidate",
        "pinyinSyntax": "not_segmentable",
        "autoCorrectionEnabled": True,
        "correctionOffered": True,
        "correctionOutcome": "accepted_correction",
        "topCorrectionPinyin": "qzxq",
        "topCorrectionText": "龘",
        "originalTopText": "靐",
        "commitScope": "whole",
        "chosenScript": "cjk",
        "exactRawMatch": False,
        "firstCorrectionPosition": None,
        "count": 1,
    }
    row.update(changes)
    return row


def rows():
    return [
        sample(count=3),
        sample(rawPinyin="qaaz", chosenText="齉", correctedPinyin="qaa",
               topCorrectionPinyin="qaa", topCorrectionText="齉",
               originalTopText="齉", count=1),
        sample(rawPinyin="qbbz", chosenText="爨", correctedPinyin="",
               topCorrectionPinyin="qbb", topCorrectionText="鱻",
               originalTopText="爨",
               correctionOutcome="kept_original_over_correction", count=4),
        sample(rawPinyin="qccz", chosenText="qccz", correctedPinyin="",
               candidateIndex=-1, selectionMethod="enter",
               correctionOutcome="raw_enter_over_correction",
               topCorrectionPinyin="qddz", topCorrectionText="麤",
               originalTopText="飍", chosenScript="ascii",
               exactRawMatch=True, count=2),
        sample(rawPinyin="qeez", chosenText="qeez", correctedPinyin="",
               candidateIndex=-1, selectionMethod="enter",
               correctionOffered=False, correctionOutcome="raw_enter",
               topCorrectionPinyin="", topCorrectionText="", originalTopText="qeez",
               chosenScript="ascii", exactRawMatch=True, count=1),
        sample(rawPinyin="qz", chosenText="贔", correctedPinyin="",
               correctionOffered=False, correctionOutcome="no_correction_offered",
               topCorrectionPinyin="", topCorrectionText="", originalTopText="贔",
               pinyinSyntax="segmentable", count=5),
    ]


def export(source_rows, **changes):
    document = {
        "format": report.FORMAT,
        "exportAppVersion": "test (synthetic)",
        "scope": "candidate_commits_and_raw_enter",
        "pinyinCorrectness": "unknown; syntax is segmentability, not user intent",
        "rowLimit": 100,
        "droppedThisProcess": 0,
        "totalSelections": sum(row["count"] for row in source_rows),
        "correctionSelections": sum(row["count"] for row in source_rows
                                    if row["correctedPinyin"]),
        "evictedSelections": 0,
        "samples": source_rows,
    }
    document.update(changes)
    return document


def cells(line):
    return [cell for cell in re.split(r"\s{2,}", line.strip()) if cell]


class UsageReportValidityTest(unittest.TestCase):
    def test_v2_exports_remain_readable_without_inventing_first_screen_positions(self):
        document = export(rows(), format=report.LEGACY_FORMAT)
        for item in document["samples"]:
            item.pop("firstCorrectionPosition")
        header, normalized = report.validate_export(document)
        self.assertEqual(report.LEGACY_FORMAT, header["format"])
        self.assertTrue(all(row["firstCorrectionPosition"] is None for row in normalized))

    def test_v3_positions_are_validated_and_grouped_by_outcome(self):
        source_rows = [
            sample(rawPinyin="qaaa", count=3, firstCorrectionPosition=0),
            sample(rawPinyin="qbbb", count=2, correctionOutcome="kept_original_over_correction",
                   correctedPinyin="", firstCorrectionPosition=3),
            sample(rawPinyin="qccc", count=4, firstCorrectionPosition=None),
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            path.write_text(json.dumps(export(source_rows), ensure_ascii=False), encoding="utf-8")
            summary = report.run(path)
        self.assertIn("First correction position on page zero", summary)
        self.assertRegex(summary, r"(?m)^0\s+1\s+3\s+3\s+0\s+0$")
        self.assertRegex(summary, r"(?m)^3-5\s+1\s+2\s+0\s+2\s+0$")
        self.assertRegex(summary, r"(?m)^not_in_first_screen\s+1\s+4\s+4\s+0\s+0$")

    def test_helpers_follow_production_field_semantics(self):
        self.assertEqual("accepted_correction", report.correction_outcome("candidate", True, "qzxq"))
        self.assertEqual("raw_enter_over_correction", report.correction_outcome("enter", True, ""))
        self.assertEqual("kept_original_over_correction", report.correction_outcome("space", True, ""))
        self.assertEqual("raw_enter", report.correction_outcome("enter", False, ""))
        self.assertEqual("no_correction_offered", report.correction_outcome("number_key", False, ""))
        self.assertEqual("cjk", report.text_script("龘"))
        self.assertEqual("ascii", report.text_script("hello"))
        self.assertEqual("mixed", report.text_script("hello龘"))
        self.assertEqual("other", report.text_script("héllo"))
        self.assertEqual("other", report.text_script(""))
        self.assertEqual("prefix_truncation", report.raw_relation("qzxqqq", "qzxq"))
        self.assertEqual("extends_raw", report.raw_relation("qzxq", "qzxqqq"))
        self.assertEqual("edit", report.raw_relation("qzxqqq", "qzxqz"))
        self.assertEqual("equal", report.raw_relation("qzxq", "qzxq"))
        self.assertEqual("none", report.raw_relation("qzxq", ""))
        self.assertEqual(3, report.minimum_search_length("lince"))
        self.assertEqual(2, report.minimum_search_length("double_pinyin"))

    def test_valid_export_summary_is_aggregate_only(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            path.write_text(json.dumps(export(rows()), ensure_ascii=False), encoding="utf-8")
            before = hashlib.sha256(path.read_bytes()).hexdigest()
            summary = report.run(path)
            self.assertEqual(before, hashlib.sha256(path.read_bytes()).hexdigest())
        for private in ("qzxqqq", "qaaz", "qbbz", "qccz", "qeez", "qz", "爨", "麤", "靐"):
            self.assertNotIn(private, summary)
        self.assertIn("validation: passed", summary)
        self.assertIn("offered=True: 4 rows / 10 selections (62.5% of selections)", summary)
        self.assertIn("offered=False: 2 rows / 6 selections (37.5% of selections)", summary)
        self.assertIn("acceptance share of offered selections: 4/10 (40.0%)", summary)
        self.assertNotIn("Local per-example details", summary)

    def test_weighted_outcome_categories_and_layers(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            path.write_text(json.dumps(export(rows()), ensure_ascii=False), encoding="utf-8")
            summary = report.run(path)
        table = {}
        for line in summary.splitlines():
            parts = cells(line)
            if parts:
                table.setdefault(parts[0], []).append(parts)
        self.assertEqual(["accepted_correction", "2", "4", "25.0%"],
                         table["accepted_correction"][0])
        self.assertEqual(["kept_original_over_correction", "1", "4", "25.0%"],
                         table["kept_original_over_correction"][0])
        self.assertEqual(["raw_enter_over_correction", "1", "2", "12.5%"],
                         table["raw_enter_over_correction"][0])
        self.assertEqual(["raw_enter", "1", "1", "6.2%"], table["raw_enter"][0])
        self.assertEqual(["no_correction_offered", "1", "5", "31.2%"],
                         table["no_correction_offered"][0])
        self.assertEqual(["accepted_text_change", "1", "3"], table["accepted_text_change"][0])
        self.assertEqual(["accepted_same_as_original_top", "1", "1"],
                         table["accepted_same_as_original_top"][0])
        self.assertEqual(["kept_original_top_at_index_0", "1", "4"],
                         table["kept_original_top_at_index_0"][0])
        self.assertEqual(["kept_original_top_displaced", "0", "0"],
                         table["kept_original_top_displaced"][0])
        self.assertEqual(["raw_enter_over_correction_exact", "1", "2"],
                         table["raw_enter_over_correction_exact"][0])
        self.assertEqual(["no_correction_offered_below_min_length", "1", "5"],
                         table["no_correction_offered_below_min_length"][0])
        self.assertEqual(["no_correction_offered_with_searchable_length", "0", "0"],
                         table["no_correction_offered_with_searchable_length"][0])
        self.assertEqual(["3-4", "4", "8", "7", "1", "4", "2", "1", "0"],
                         next(row for row in table["3-4"] if len(row) == 9 and row[1] == "4"))
        self.assertEqual(["prefix_truncation", "3", "8", "4", "4", "0"],
                         next(row for row in table["prefix_truncation"] if len(row) == 6))
        self.assertEqual(["edit", "1", "2", "0", "0", "2"],
                         next(row for row in table["edit"] if len(row) == 6 and row[1] == "1"))
        self.assertEqual(["0", "4", "13", "4", "4", "0", "0", "5"],
                         table["0"][0])
        self.assertEqual(["enter(-1)", "2", "3", "0", "0", "2", "1", "0"],
                         table["enter(-1)"][0])
        checks = {}
        for line in summary.splitlines():
            if line.startswith("  ") and line.strip().startswith(("...", "offered", "accepted",
                                                                   "kept", "prefix", "raw_",
                                                                   "no_correction")):
                parts = cells(line)
                checks[parts[0]] = parts[1:]
            else:
                parts = cells(line)
                if len(parts) == 4:
                    checks[parts[0]] = parts[1:]
        self.assertEqual(["1", "1", "6.2%"], checks["offered and topCorrectionText == originalTopText"])
        self.assertEqual(["1", "1", "6.2%"], checks["accepted and chosenText == originalTopText"])
        self.assertEqual(["2", "4", "25.0%"], checks["accepted and chosenText == topCorrectionText"])
        self.assertEqual(["1", "4", "25.0%"], checks["kept and chosenText == originalTopText and index == 0"])
        self.assertEqual(["3", "8", "50.0%"], checks["prefix-truncation top correction"])
        self.assertEqual(["2", "4", "25.0%"], checks["...accepted"])
        self.assertEqual(["1", "4", "25.0%"], checks["...kept"])
        self.assertEqual(["0", "0", "0.0%"], checks["...raw_enter_over_correction"])
        self.assertEqual(["1", "2", "12.5%"], checks["raw_enter_over_correction with exactRawMatch"])
        self.assertEqual(["1", "5", "31.2%"], checks["no_correction_offered below schema minimum length"])

    def test_details_are_opt_in_and_limited(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            path.write_text(json.dumps(export(rows()), ensure_ascii=False), encoding="utf-8")
            top_one = report.run(path, details=1)
            all_rows = report.run(path, details=0)
            filtered = report.run(path, details=0, raw_filter=["qbbz"])
        self.assertIn("Local per-example details (do not commit; showing 1 of 6 rows)", top_one)
        self.assertIn("qz", cells(next(line for line in top_one.splitlines()
                                        if line.startswith("5 "))))
        self.assertNotIn("qbbz", top_one)
        self.assertIn("Local per-example details (do not commit; showing 6 of 6 rows)", all_rows)
        for private in ("qzxqqq", "qaaz", "qbbz", "qccz", "qeez", "qz", "爨", "麤"):
            self.assertIn(private, all_rows)
        self.assertIn("showing 1 of 1 rows", filtered)
        self.assertIn("qbbz", filtered)
        self.assertNotIn("qzxqqq", filtered)
        self.assertNotIn("qccz", filtered)

    def test_cli_default_is_aggregate_and_filters_work(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            path.write_text(json.dumps(export(rows()), ensure_ascii=False), encoding="utf-8")
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                status = report.main([str(path)])
            self.assertEqual(0, status)
            self.assertNotIn("qbbz", output.getvalue())
            self.assertIn("Offered menu", output.getvalue())
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                status = report.main([str(path), "--details", "--raw", "qbbz"])
            self.assertEqual(0, status)
            self.assertIn("qbbz", output.getvalue())
            self.assertIn("--raw selected 1 of 6 rows", output.getvalue())
            self.assertNotIn("qzxqqq", output.getvalue())
            error = io.StringIO()
            with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(error):
                status = report.main([str(path), "--raw", "missing"])
            self.assertEqual(2, status)
            self.assertIn("absent from export", error.getvalue())

    def test_rejects_other_formats_and_invalid_json(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "usage.json"
            document = export(rows(), format="lince-correction-usage-v1")
            path.write_text(json.dumps(document), encoding="utf-8")
            with self.assertRaisesRegex(report.ReportError, "unsupported format"):
                report.load_export(path)
            path.write_text("{not json", encoding="utf-8")
            with self.assertRaisesRegex(report.ReportError, "not valid JSON"):
                report.load_export(path)
            output = io.StringIO()
            with contextlib.redirect_stdout(output):
                status = report.main([str(path)])
            self.assertEqual(2, status)
            self.assertEqual("", output.getvalue())

    def test_rejects_header_and_sample_contract_violations(self):
        def mutate(check, message, change):
            document = export(rows())
            change(document)
            with self.subTest(message=message):
                with self.assertRaisesRegex(report.ReportError, message):
                    report.validate_export(document)

        mutate(None, "missing samples", lambda d: d.pop("samples"))
        mutate(None, "expected array", lambda d: d.__setitem__("samples", {}))
        mutate(None, "positive integer", lambda d: d.__setitem__("rowLimit", 0))
        mutate(None, "exceeds rowLimit", lambda d: d.__setitem__("rowLimit", 2))
        mutate(None, "non-negative integer", lambda d: d.__setitem__("droppedThisProcess", -1))
        mutate(None, "totalSelections", lambda d: d.__setitem__("totalSelections", 17))
        mutate(None, "correctionSelections", lambda d: d.__setitem__("correctionSelections", 3))
        mutate(None, "expected object", lambda d: d["samples"].append("row"))
        mutate(None, "missing fields", lambda d: d["samples"][0].pop("chosenScript"))
        mutate(None, "unexpected fields", lambda d: d["samples"][0].__setitem__("extra", 1))
        mutate(None, "rawPinyin", lambda d: d["samples"][0].__setitem__("rawPinyin", "QZXQQQ"))
        mutate(None, "schema", lambda d: d["samples"][0].__setitem__("schema", "other"))
        mutate(None, "pinyinSyntax", lambda d: d["samples"][0].__setitem__("pinyinSyntax", "unknown"))
        mutate(None, "selectionMethod", lambda d: d["samples"][0].__setitem__("selectionMethod", "tap"))
        mutate(None, "commitScope", lambda d: d["samples"][0].__setitem__("commitScope", "sentence"))
        mutate(None, "chosenScript", lambda d: d["samples"][0].__setitem__("chosenScript", "unknown"))
        mutate(None, "correctionOutcome", lambda d: d["samples"][0].__setitem__("correctionOutcome", "other"))
        mutate(None, "expected boolean", lambda d: d["samples"][0].__setitem__("correctionOffered", 1))
        mutate(None, "positive integer", lambda d: d["samples"][2].__setitem__("count", 0))
        mutate(None, "positive integer", lambda d: d["samples"][2].__setitem__("count", True))
        mutate(None, "candidateIndex", lambda d: d["samples"][0].__setitem__("candidateIndex", -2))
        mutate(None, "lowercase pinyin", lambda d: d["samples"][0].__setitem__("correctedPinyin", "QZXQ"))
        mutate(None, "does not match method/offered/corrected",
               lambda d: d["samples"][0].__setitem__("correctionOutcome", "kept_original_over_correction"))
        mutate(None, "does not match chosenText",
               lambda d: d["samples"][0].__setitem__("chosenScript", "ascii"))
        mutate(None, "does not match chosenText/rawPinyin",
               lambda d: d["samples"][3].__setitem__("exactRawMatch", False))
        mutate(None, "must match top correction fields",
               lambda d: d["samples"][0].__setitem__("topCorrectionText", ""))
        mutate(None, "Enter observation must be -1",
               lambda d: d["samples"][3].__setitem__("candidateIndex", 0))
        mutate(None, "Enter observation must keep raw input",
               lambda d: d["samples"][3].update(chosenText="qcc", exactRawMatch=False))
        mutate(None, "non-Enter selection must be non-negative",
               lambda d: d["samples"][0].__setitem__("candidateIndex", -1))
        mutate(None, "must not be empty",
               lambda d: d["samples"][0].__setitem__("chosenText", ""))
        mutate(None, "set without offered correction",
               lambda d: d["samples"][4].__setitem__("correctedPinyin", "qeez"))
        mutate(None, "duplicate grouping key", lambda d: d["samples"].append(copy.deepcopy(d["samples"][0])))
        mutate(None, "missing format", lambda d: d.pop("format"))
        mutate(None, "expected non-empty string", lambda d: d.__setitem__("exportAppVersion", ""))


if __name__ == "__main__":
    unittest.main()
