#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Synthetic fixture tests for the independent Chinese corpus intake validator."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest

import corpus_intake as intake


class CorpusIntakeTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)

    def write_tsv(self, lines):
        path = self.root / "intake.tsv"
        path.write_text("\n".join(lines) + "\n", encoding="utf-8")
        return path

    def test_valid_rows_and_deterministic_recomputed_split(self):
        tsv = self.write_tsv([
            "sentence_id\ttext\tsource_group\tlicense\tsplit\tsource_url",
            "s1\t今天天气真不错。\tgrp-a\tCC0-1.0\ttest\thttps://example.org/corpus",
            "s2\t明天我要去北京。\tgrp-b\tCC0-1.0\ttrain\thttps://example.org/corpus",
            "s3\t你好世界。\tgrp-a\tApache-2.0\ttest\thttps://example.org/corpus",
        ])
        manifest = intake.validate_tsv(tsv)
        self.assertEqual(hashlib.sha256(tsv.read_bytes()).hexdigest(), manifest["inputSha256"])
        self.assertFalse(manifest["externalSplitTrusted"])
        self.assertEqual(3, manifest["counts"]["acceptedRows"])
        self.assertEqual(0, manifest["counts"]["rejectedRows"])
        self.assertEqual(
            2,
            manifest["splits"]["development"]["uniqueSourceGroups"] +
            manifest["splits"]["acceptance"]["uniqueSourceGroups"],
        )
        self.assertEqual({"CC0-1.0": 2, "Apache-2.0": 1}, manifest["sourceInfo"]["declaredLicenses"])
        self.assertFalse(manifest["gates"]["realMenuCoverageVerified"])
        self.assertFalse(manifest["gates"]["qualityPassed"])
        self.assertFalse(manifest["gates"]["sufficientForQualityClaim"])
        self.assertIn("minimum bootstrap floor", manifest["gates"]["note"])

    def test_rejects_missing_fields_non_chinese_and_duplicates(self):
        tsv = self.write_tsv([
            "sentence_id\ttext\tsource_group\tlicense",
            "s1\t今天天气真好。\tgrp-1\tCC0-1.0",
            "s2\t  今天天气真好。\tgrp-2\tCC0-1.0",  # line 3: duplicate normalized sentence
            "s3\t\tgrp-3\tCC0-1.0",                   # line 4: empty text
            "s4\t你好世界。\t\tCC0-1.0",               # line 5: missing source_group
            "s5\t你好世界。\tgrp-5\t",                 # line 6: missing license
            "s6\thello world 123\tgrp-6\tCC0-1.0",    # line 7: non-chinese
            "\t欢迎光临。\tgrp-7\tCC0-1.0",           # line 8: missing sentence_id
            "s1\t不同的句子。\tgrp-8\tCC0-1.0",       # line 9: duplicate sentence_id
        ])
        manifest = intake.validate_tsv(tsv)
        self.assertEqual(1, manifest["counts"]["acceptedRows"])
        self.assertEqual(7, manifest["counts"]["rejectedRows"])
        by_line = {row["lineNumber"]: row["reason"] for row in manifest["rejections"]}
        self.assertEqual("duplicate-normalized-sentence", by_line[3])
        self.assertEqual("empty-text", by_line[4])
        self.assertEqual("missing-source-group", by_line[5])
        self.assertEqual("missing-license", by_line[6])
        self.assertEqual("non-chinese-text", by_line[7])
        self.assertEqual("missing-sentence-id", by_line[8])
        self.assertEqual("duplicate-sentence-id", by_line[9])

    def test_rejects_cross_split_sentence_leakage_and_source_group_overlap(self):
        tsv = self.write_tsv([
            "sentence_id\ttext\tsource_group\tlicense\tsplit",
            "s1\t我们在公园散步。\tshared-author\tCC0-1.0\ttrain",
            "s2\t今天下午开会。\tshared-author\tCC0-1.0\tacceptance",
            "s3\t跨切分重复句子。\tauthor-x\tCC0-1.0\tdevelopment",
            "s4\t跨切分重复句子。\tauthor-y\tCC0-1.0\ttest",
            "s5\t完全独立的句子。\tauthor-clean\tCC0-1.0\tacceptance",
        ])
        manifest = intake.validate_tsv(tsv)
        self.assertEqual(1, manifest["counts"]["acceptedRows"])
        self.assertEqual(2, manifest["counts"]["sourceGroupCrossSplitOverlapCount"])
        self.assertEqual(2, manifest["counts"]["crossSplitSentenceLeakageCount"])
        self.assertEqual(4, manifest["counts"]["rejectedRows"])

    def test_thirty_acceptance_groups_only_marks_bootstrap_floor(self):
        # Generate synthetic unique source groups until acceptance split reaches >= 30.
        lines = ["sentence_id\ttext\tsource_group\tlicense"]
        acc_count = 0
        idx = 0
        while acc_count < 30:
            group = f"syn-author-{idx}"
            lines.append(f"id-{idx}\t第{idx}条独立合成中文句子。\t{group}\tCC0-1.0")
            if intake.compute_split(group) == "acceptance":
                acc_count += 1
            idx += 1
        manifest = intake.validate_tsv(self.write_tsv(lines))
        self.assertGreaterEqual(manifest["splits"]["acceptance"]["uniqueSourceGroups"], 30)
        self.assertTrue(manifest["gates"]["acceptanceSourceGroupsMet"])
        self.assertFalse(manifest["gates"]["c1bDataSideMinFloorMet"])
        self.assertFalse(manifest["gates"]["qualityPassed"])
        self.assertFalse(manifest["gates"]["sufficientForQualityClaim"])


if __name__ == "__main__":
    unittest.main()
