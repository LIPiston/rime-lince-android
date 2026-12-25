#!/usr/bin/env python3
"""Meaningful data-pipeline regressions; real Rime behaviour is tested separately."""
import argparse
import importlib.util
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
RESOURCES = Path(__file__).resolve().parent / "resources"
spec = importlib.util.spec_from_file_location("prediction", Path(__file__).with_name("prediction.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
NATIVE = None


class PredictionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)
        self.source = self.work / "input.tsv"
        shutil.copy2(RESOURCES / "fixture.tsv", self.source)
        self.registry = RESOURCES / "sources.json"

    def build(self, name, tool=None):
        output = self.work / name
        result = subprocess.run(["python3", "-B", str(Path(__file__).resolve().parent / "prediction.py"), "build",
                                 "--input", str(self.source), "--sources", str(self.registry),
                                 "--native-tool", str(tool or NATIVE / "native_tool"), "--output", str(output)],
                                text=True, capture_output=True)
        return result, output

    def test_native_roundtrip_reproducibility_and_top_k(self):
        first, a = self.build("a")
        second, b = self.build("b")
        self.assertEqual(first.returncode, 0, first.stderr)
        self.assertEqual(second.returncode, 0, second.stderr)
        for name in ("predict.db", "entries.json", "manifest.json"):
            self.assertEqual((a / name).read_bytes(), (b / name).read_bytes())
        entries = json.loads((a / "entries.json").read_text())
        self.assertEqual(len(entries["你好"]), 4)
        self.assertEqual(entries["你好"][0]["candidate"], "学习")
        self.assertEqual(json.loads((a / "manifest.json").read_text())["status"], "functional-fixture")

    def test_deduplicate_ties_and_input_order(self):
        registry = {"a": {}, "b": {}}
        header = "context\tcandidate\tweight\tsource\n"
        rows = ["你好\t世界\t20\ta\n", "你好\t学习\t20\tb\n", "你好\t世界\t10\tb\n"]
        results = []
        for order in (rows, list(reversed(rows))):
            self.source.write_text(header + "".join(order))
            entries, counts = module.read_rows(self.source, registry, 4)
            results.append(entries)
            self.assertEqual(counts["unique_pairs"], 2)
        self.assertEqual(results[0], results[1])
        self.assertEqual(results[0]["你好"][0], {"candidate": "世界", "weight": 20, "sources": ["a", "b"]})

    def test_reject_bad_imports(self):
        header = "context\tcandidate\tweight\tsource\n"
        for row in ("你好\t世界\tnan\ta", "你好\t世界\tinf\ta", "你好\t世界\t0\ta",
                    "你好\t世界\t-1\ta", "你好\t世界\t1000001\ta", "hello\t世界\t1\ta",
                    "你好\t世 界\t1\ta", "你" * 17 + "\t世界\t1\ta", "你好\t世界\t1\tunknown",
                    "你好\t世界\t1\ta\textra", "你好\t世界\t1"):
            with self.subTest(row=row):
                self.source.write_text(header + row + "\n")
                with self.assertRaises(ValueError): module.read_rows(self.source, {"a": {}}, 4)
        self.source.write_text(header)
        with self.assertRaises(ValueError): module.read_rows(self.source, {"a": {}}, 4)

    def test_failed_build_has_no_bundle(self):
        result, output = self.build("failed", tool=Path("/bin/false"))
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(output.exists())

    def test_corruption_rejected_before_native_load(self):
        result, output = self.build("bundle")
        self.assertEqual(result.returncode, 0, result.stderr)
        args = argparse.Namespace(bundle=output)
        module.verify(args)
        (output / "predict.db").write_bytes(b"Rime::Predict/1.0")
        with self.assertRaises(ValueError): module.verify(args)

    def test_coverage_reads_without_modifying_dictionary(self):
        dictionary = self.work / "small.dict.yaml"
        original = "---\nname: small\n...\n你好\tni hao\t100\n世界\tshi jie\t100\n"
        dictionary.write_text(original)
        result = module.coverage({"你好": [{"candidate": "世界"}, {"candidate": "学习"}]}, [dictionary])
        self.assertEqual(result["covered"], 2)
        self.assertEqual(result["missing"], ["学习"])
        self.assertEqual(dictionary.read_text(), original)

    def test_evaluation_rank_coverage_and_invalid_labels(self):
        result, output = self.build("bundle")
        self.assertEqual(result.returncode, 0, result.stderr)
        cases = self.work / "smoke.jsonl"
        labels = [{"id": "top1", "context": "你好", "acceptable": ["学习", "朋友"]},
                  {"id": "top4", "context": "你好", "acceptable": ["再见"]},
                  {"id": "empty", "context": "不存在", "acceptable": ["测试"]}]
        cases.write_text("\n".join(json.dumps(row) for row in labels))
        args = argparse.Namespace(bundle=output, cases=cases, output=self.work / "evaluation.json")
        module.evaluate(args)
        report = json.loads(args.output.read_text())
        self.assertEqual(report["top_k_hits"], {"1": 1, "3": 1, "4": 2})
        self.assertEqual(report["no_result"], 1)
        self.assertEqual(report["known_acceptable_pairs"], 3)
        for invalid in ([labels[0], labels[0]],
                        [{"id": "bad", "context": "你好", "acceptable": "学习"}],
                        [{"id": "bad", "context": "hello", "acceptable": ["学习"]}]):
            cases.write_text("\n".join(json.dumps(row) for row in invalid))
            with self.assertRaises(ValueError): module.evaluate(args)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--native", type=Path, required=True)
    args, rest = parser.parse_known_args()
    NATIVE = args.native
    unittest.main(argv=[__file__] + rest)
