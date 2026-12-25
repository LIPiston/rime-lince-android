#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
import importlib.util
import hashlib
import tempfile
import unittest
from pathlib import Path


MODULE_PATH = Path(__file__).with_name("evaluate.py")
SPEC = importlib.util.spec_from_file_location("candidate_rerank_evaluate", MODULE_PATH)
assert SPEC and SPEC.loader
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def capture(cases):
    return {
        "manifest": {
            "formatVersion": 1,
            "datasetId": "fixture-v1",
            "datasetSha256": "0" * 64,
            "source": "unit-test fixture",
        },
        "cases": cases,
    }


def case(case_id, kind, candidates, target, **extra):
    input_text = extra.pop("input", case_id)
    return {
        "id": case_id,
        "unitId": case_id,
        "split": "validation",
        "kind": kind,
        "input": input_text,
        "target": target,
        "candidates": candidates,
        **extra,
    }


def candidate(text, native_index):
    return {"text": text, "nativeIndex": native_index}


class CandidateRerankEvaluationTest(unittest.TestCase):
    def test_compare_reports_quality_and_safety_metrics(self):
        baseline = capture([
            case("target", "target", [candidate("错", 0), candidate("对", 1)], "对"),
            case("normal", "normal", [candidate("原", 3), candidate("次", 4)], None),
            case("protected", "protected", [candidate("保留", 5)], None),
        ])
        variant = capture([
            case("target", "target", [candidate("对", 1), candidate("错", 0)], "对"),
            case("normal", "normal", [candidate("改", 3), candidate("原", 4)], None),
            case("protected", "protected", [candidate("变", 5)], None,
                 fallback=True,
                 mappingChecks=[{
                     "displayIndex": 0,
                     "expectedNativeIndex": 5,
                     "requestedNativeIndex": 5,
                     "committedText": "错文",
                     "status": "mismatch",
                 }]),
        ])

        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=100,
            seed=7,
        )

        self.assertEqual(3, result["cases"])
        self.assertEqual(1, result["metrics"]["cases"])
        self.assertEqual(0, result["metrics"]["baselineTop1"])
        self.assertEqual(1, result["metrics"]["top1"])
        self.assertEqual(1, result["metrics"]["pairedTop1Delta"])
        self.assertEqual(1, result["normalTop1ChangeRate"])
        self.assertEqual(1, result["protectedTop1ChangeRate"])
        self.assertEqual(1, result["variantFallbackRate"])
        self.assertEqual(1, result["variantFallbackObservations"])
        self.assertEqual({"baseline": 0, "variant": 1}, result["mappingErrors"])
        self.assertEqual({"baseline": 0, "variant": 1}, result["mappingChecks"])
        self.assertEqual({"baseline": 0, "variant": 0}, result["mappingPassed"])
        self.assertEqual({"baseline": 0, "variant": 0}, result["mappingUnobservable"])
        self.assertEqual(1, result["metrics"]["bootstrapUnits"])
        self.assertIsNone(result["metrics"]["pairedTop1DeltaBootstrap95"])

    def test_bootstrap_samples_independent_units_not_related_cases(self):
        baseline = capture([
            case(f"clustered-{index}", "target", [candidate("甲", 1)], "乙", unitId="speaker-a")
            for index in range(12)
        ] + [case("independent", "target", [candidate("甲", 1)], "乙", unitId="speaker-b")])
        variant = capture([
            case(f"clustered-{index}", "target", [candidate("乙", 1)], "乙", unitId="speaker-a")
            for index in range(12)
        ] + [case("independent", "target", [candidate("甲", 1)], "乙", unitId="speaker-b")])

        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=2_000,
            seed=9,
        )

        self.assertEqual(13, result["metrics"]["cases"])
        self.assertEqual(2, result["metrics"]["bootstrapUnits"])
        self.assertIsNone(result["metrics"]["pairedTop1DeltaBootstrap95"])

    def test_bootstrap_interval_is_available_with_enough_independent_units(self):
        baseline_cases = []
        variant_cases = []
        for index in range(40):
            baseline_cases.append(case(f"case-{index}", "target", [candidate("错", 0)], "对"))
            variant_cases.append(case(f"case-{index}", "target", [candidate("对", 0)], "对"))
        result = MODULE.compare(
            MODULE.load_capture_object(capture(baseline_cases)),
            MODULE.load_capture_object(capture(variant_cases)),
            bootstrap_rounds=100,
            seed=4,
        )
        self.assertEqual(40, result["metrics"]["bootstrapUnits"])
        self.assertEqual([1.0, 1.0], result["metrics"]["pairedTop1DeltaBootstrap95"])

    def test_duplicate_native_index_is_rejected(self):
        value = capture([case("bad", "target", [candidate("甲", 1), candidate("乙", 1)], "甲")])
        with self.assertRaisesRegex(MODULE.CaptureError, "duplicate nativeIndex"):
            MODULE.load_capture_object(value)

    def test_capture_configuration_requires_a_boolean_correction_control(self):
        for configuration in (None, [], {}, {"autoCorrection": 1}, {"autoCorrection": "off"}):
            with self.subTest(configuration=configuration):
                value = capture([case("one", "target", [candidate("甲", 1)], "甲")])
                value["manifest"]["configuration"] = configuration
                with self.assertRaisesRegex(MODULE.CaptureError, "autoCorrection must be a boolean"):
                    MODULE.load_capture_object(value)

    def test_comparison_rejects_mismatched_or_missing_configuration(self):
        for configuration in (None, {"autoCorrection": True}):
            with self.subTest(configuration=configuration):
                left = capture([case("one", "target", [candidate("甲", 1)], "甲")])
                right = capture([case("one", "target", [candidate("甲", 1)], "甲")])
                left["manifest"]["configuration"] = {"autoCorrection": False}
                if configuration is not None:
                    right["manifest"]["configuration"] = configuration
                with self.assertRaisesRegex(MODULE.CaptureError, "configuration"):
                    MODULE.compare(MODULE.load_capture_object(left), MODULE.load_capture_object(right), 0, 1)

    def test_matching_configuration_is_reported_without_inventing_legacy_controls(self):
        for known in (False, True):
            with self.subTest(known=known):
                value = capture([case("one", "target", [candidate("甲", 1)], "甲")])
                if known:
                    value["manifest"]["configuration"] = {"autoCorrection": False}
                parsed = MODULE.load_capture_object(value)
                report = MODULE.compare(parsed, parsed, 0, 1)
                self.assertEqual(known, report["configurationComparable"])

    def test_different_dataset_is_rejected(self):
        left = capture([case("one", "target", [candidate("甲", 1)], "甲")])
        right = capture([case("one", "target", [candidate("甲", 1)], "甲")])
        right["manifest"]["datasetSha256"] = "1" * 64
        with self.assertRaisesRegex(MODULE.CaptureError, "datasetSha256"):
            MODULE.compare(
                MODULE.load_capture_object(left),
                MODULE.load_capture_object(right),
                bootstrap_rounds=0,
                seed=1,
            )

    def test_capture_dataset_hash_is_checked_against_frozen_file(self):
        one = case("one", "target", [candidate("甲", 1)], "甲")
        value = capture([one])
        dataset_object = {
            "datasetId": "fixture-v1",
            "cases": [{key: one[key] for key in ("id", "unitId", "split", "kind", "input", "target")}],
        }
        content = (MODULE.json.dumps(dataset_object, ensure_ascii=False) + "\n").encode()
        value["manifest"]["datasetSha256"] = hashlib.sha256(content).hexdigest()
        parsed = MODULE.load_capture_object(value)
        with tempfile.TemporaryDirectory() as directory:
            dataset = Path(directory) / "dataset.json"
            dataset.write_bytes(content)
            MODULE.verify_dataset(parsed, dataset)
            dataset.write_bytes(content + b" ")
            with self.assertRaisesRegex(MODULE.CaptureError, "does not match"):
                MODULE.verify_dataset(parsed, dataset)

    def test_capture_cases_must_match_frozen_labels_and_units(self):
        one = case("one", "target", [candidate("甲", 1)], "甲", unitId="unit-a")
        value = capture([one])
        dataset_object = {
            "datasetId": "fixture-v1",
            "cases": [{key: one[key] for key in ("id", "unitId", "split", "kind", "input", "target")}],
        }
        content = (MODULE.json.dumps(dataset_object, ensure_ascii=False) + "\n").encode()
        value["manifest"]["datasetSha256"] = hashlib.sha256(content).hexdigest()
        parsed = MODULE.load_capture_object(value)
        with tempfile.TemporaryDirectory() as directory:
            dataset = Path(directory) / "dataset.json"
            dataset.write_bytes(content)
            MODULE.verify_dataset(parsed, dataset)
            value["cases"][0]["target"] = "乙"
            altered = MODULE.load_capture_object(value)
            with self.assertRaisesRegex(MODULE.CaptureError, "target does not match"):
                MODULE.verify_dataset(altered, dataset)

    def test_capture_input_must_match_frozen_input(self):
        one = case("one", "target", [candidate("甲", 1)], "甲", input="jia")
        value = capture([one])
        dataset_object = {
            "datasetId": "fixture-v1",
            "cases": [{key: one[key] for key in ("id", "unitId", "split", "kind", "input", "target")}],
        }
        content = (MODULE.json.dumps(dataset_object, ensure_ascii=False) + "\n").encode()
        value["manifest"]["datasetSha256"] = hashlib.sha256(content).hexdigest()
        with tempfile.TemporaryDirectory() as directory:
            dataset = Path(directory) / "dataset.json"
            dataset.write_bytes(content)
            MODULE.verify_dataset(MODULE.load_capture_object(value), dataset)
            value["cases"][0]["input"] = "ji"
            with self.assertRaisesRegex(MODULE.CaptureError, "input does not match"):
                MODULE.verify_dataset(MODULE.load_capture_object(value), dataset)

    def test_comparison_rejects_different_device_identity(self):
        baseline = capture([case("one", "target", [candidate("甲", 1)], "甲")])
        variant = capture([case("one", "target", [candidate("甲", 1)], "甲")])
        baseline["manifest"]["device"] = {"tag": "device-a", "api": 35, "model": "test", "abi": "arm64-v8a"}
        variant["manifest"]["device"] = {"tag": "device-b", "api": 35, "model": "test", "abi": "arm64-v8a"}
        with self.assertRaisesRegex(MODULE.CaptureError, "different device identity"):
            MODULE.compare(
                MODULE.load_capture_object(baseline),
                MODULE.load_capture_object(variant),
                bootstrap_rounds=0,
                seed=1,
            )

    def test_empty_candidate_set_is_retained_as_unavailable_case(self):
        baseline = capture([case("empty", "target", [], "目标")])
        variant = capture([case("empty", "target", [candidate("目标", 3)], "目标")])
        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=0,
            seed=1,
        )
        self.assertEqual(1, result["metrics"]["cases"])
        self.assertEqual(0, result["metrics"]["baselineCandidateAvailability"])
        self.assertEqual(1, result["metrics"]["candidateAvailability"])

    def test_fallback_rate_is_unknown_when_capture_has_no_fallback_observations(self):
        baseline = capture([case("one", "target", [candidate("甲", 1)], "甲")])
        variant = capture([case("one", "target", [candidate("甲", 1)], "甲", fallback=None)])
        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=0,
            seed=1,
        )
        self.assertIsNone(result["variantFallbackRate"])
        self.assertEqual(0, result["variantFallbackObservations"])

    def test_unit_identity_must_match_between_captures(self):
        baseline = capture([case("one", "target", [candidate("甲", 1)], "甲", unitId="a")])
        variant = capture([case("one", "target", [candidate("甲", 1)], "甲", unitId="b")])
        with self.assertRaisesRegex(MODULE.CaptureError, "metadata differs"):
            MODULE.compare(
                MODULE.load_capture_object(baseline),
                MODULE.load_capture_object(variant),
                bootstrap_rounds=0,
                seed=1,
            )

    def test_mapping_check_must_reference_displayed_native_candidate(self):
        value = capture([
            case(
                "bad-mapping",
                "target",
                [candidate("甲", 1)],
                "甲",
                mappingChecks=[{
                    "displayIndex": 0,
                    "expectedNativeIndex": 2,
                    "observedNativeIndex": 2,
                }],
            )
        ])
        with self.assertRaisesRegex(MODULE.CaptureError, "does not match displayed candidate"):
            MODULE.load_capture_object(value)

    def test_unobservable_mapping_is_not_reported_as_a_mismatch(self):
        baseline_case = case(
            "unobservable-mapping",
            "target",
            [candidate("目标", 7)],
            "目标",
            mappingChecks=[{
                "displayIndex": 0,
                "expectedNativeIndex": 7,
                "requestedNativeIndex": None,
                "committedText": None,
                "status": "unobservable",
                "reason": "candidate-changed",
            }],
        )
        variant_case = case("unobservable-mapping", "target", [candidate("目标", 7)], "目标")
        result = MODULE.compare(
            MODULE.load_capture_object(capture([baseline_case])),
            MODULE.load_capture_object(capture([variant_case])),
            bootstrap_rounds=0,
            seed=1,
        )
        self.assertEqual({"baseline": 0, "variant": 0}, result["mappingErrors"])
        self.assertEqual({"baseline": 1, "variant": 0}, result["mappingChecks"])
        self.assertEqual({"baseline": 1, "variant": 0}, result["mappingUnobservable"])

    def test_matching_mapping_probe_is_reported_separately(self):
        baseline_case = case("mapped", "normal", [candidate("候选", 3)], None)
        variant_case = case(
            "mapped",
            "normal",
            [candidate("候选", 3)],
            None,
            mappingChecks=[{
                "displayIndex": 0,
                "expectedNativeIndex": 3,
                "requestedNativeIndex": 3,
                "committedText": "候选",
                "status": "matched",
            }],
        )
        result = MODULE.compare(
            MODULE.load_capture_object(capture([baseline_case])),
            MODULE.load_capture_object(capture([variant_case])),
            bootstrap_rounds=0,
            seed=1,
        )
        self.assertEqual({"baseline": 0, "variant": 1}, result["mappingPassed"])
        self.assertEqual({"baseline": 0, "variant": 0}, result["mappingErrors"])
        self.assertEqual({"baseline": 0, "variant": 0}, result["mappingUnobservable"])

    def test_target_label_order_does_not_change_frozen_target_identity(self):
        frozen_case = case("two-targets", "target", [], ["甲", "乙"])
        capture_case = case("two-targets", "target", [], ["乙", "甲"])
        dataset_object = {
            "datasetId": "fixture-v1",
            "cases": [{key: frozen_case[key] for key in ("id", "unitId", "split", "kind", "input", "target")}],
        }
        content = (MODULE.json.dumps(dataset_object, ensure_ascii=False) + "\n").encode()
        value = capture([capture_case])
        value["manifest"]["datasetSha256"] = hashlib.sha256(content).hexdigest()
        with tempfile.TemporaryDirectory() as directory:
            dataset = Path(directory) / "dataset.json"
            dataset.write_bytes(content)
            MODULE.verify_dataset(MODULE.load_capture_object(value), dataset)

    def test_unlabeled_cases_do_not_dilute_quality_metrics(self):
        baseline = capture([
            case("labeled", "target", [candidate("错", 0), candidate("对", 1)], "对"),
            case("protected", "protected", [candidate("原", 2)], None),
        ])
        variant = capture([
            case("labeled", "target", [candidate("对", 1), candidate("错", 0)], "对"),
            case("protected", "protected", [candidate("改", 2)], None),
        ])

        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=100,
            seed=7,
        )

        self.assertEqual(2, result["cases"])
        self.assertEqual(1, result["metrics"]["cases"])
        self.assertEqual(1, result["metrics"]["pairedTop1Delta"])
        self.assertEqual(1, result["metrics"]["top1"])

    def test_target_native_indices_disambiguate_identical_text(self):
        baseline = capture([
            case(
                "duplicate-text",
                "target",
                [candidate("同文", 8), candidate("同文", 9)],
                "同文",
                targetNativeIndices=[9],
            )
        ])
        variant = capture([
            case(
                "duplicate-text",
                "target",
                [candidate("同文", 8), candidate("同文", 9)],
                "同文",
                targetNativeIndices=[9],
            )
        ])

        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=100,
            seed=7,
        )

        self.assertEqual(0, result["metrics"]["top1"])
        self.assertEqual(1, result["metrics"]["candidateAvailability"])

    def test_unlabeled_only_group_has_no_quality_claim(self):
        baseline = capture([case("protected", "protected", [candidate("原", 2)], None)])
        variant = capture([case("protected", "protected", [candidate("改", 2)], None)])

        result = MODULE.compare(
            MODULE.load_capture_object(baseline),
            MODULE.load_capture_object(variant),
            bootstrap_rounds=100,
            seed=7,
        )

        self.assertEqual(0, result["metrics"]["cases"])
        self.assertIsNone(result["metrics"]["top1"])
        self.assertEqual(0, result["groups"]["validation/protected"]["labeledCases"])
        self.assertIsNone(result["groups"]["validation/protected"]["pairedTop1Delta"])


if __name__ == "__main__":
    unittest.main()
