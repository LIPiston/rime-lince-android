#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Compare candidate orders captured from the real native/Android path.

This tool deliberately does not implement a ranking model.  It consumes two
captures made from the same frozen case set and reports paired quality and
interaction evidence.  A capture is a JSON object with a ``manifest`` and a
``cases`` array; see docs/tools/CANDIDATE_RERANKING_EVALUATION.zh-CN.md.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import random
from pathlib import Path
from typing import Any


MAX_CANDIDATES = 256
DEFAULT_BOOTSTRAP = 4_000
MIN_BOOTSTRAP_UNITS = 30


class CaptureError(ValueError):
    """The capture cannot be used as evidence."""


def _read(path: Path) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise CaptureError(f"cannot read capture {path}: {error}") from error
    if not isinstance(value, dict):
        raise CaptureError(f"capture {path} is not an object")
    return value


def _non_empty_string(value: Any, name: str) -> str:
    if not isinstance(value, str) or not value:
        raise CaptureError(f"{name} must be a non-empty string")
    return value


def _validate_mapping_checks(case: dict[str, Any], name: str) -> tuple[int, int, int, int]:
    checks = case.get("mappingChecks", [])
    if not isinstance(checks, list):
        raise CaptureError(f"{name}.mappingChecks must be an array")
    passed = errors = unobservable = 0
    for index, check in enumerate(checks):
        if not isinstance(check, dict):
            raise CaptureError(f"{name}.mappingChecks[{index}] must be an object")
        for key in ("displayIndex", "expectedNativeIndex"):
            value = check.get(key)
            if type(value) is not int or value < 0:
                raise CaptureError(f"{name}.mappingChecks[{index}].{key} must be a non-negative integer")
        observed_native_index = check.get("observedNativeIndex")
        if observed_native_index is not None and (type(observed_native_index) is not int or observed_native_index < 0):
            raise CaptureError(
                f"{name}.mappingChecks[{index}].observedNativeIndex must be a non-negative integer or null"
            )
        display_index = check["displayIndex"]
        if display_index >= len(case["candidates"]):
            raise CaptureError(f"{name}.mappingChecks[{index}].displayIndex is outside candidates")
        if check["expectedNativeIndex"] != case["candidates"][display_index]["nativeIndex"]:
            raise CaptureError(
                f"{name}.mappingChecks[{index}].expectedNativeIndex does not match displayed candidate"
            )
        status = check.get("status")
        if not isinstance(status, str) or status not in {"matched", "mismatch", "unobservable"}:
            raise CaptureError(f"{name}.mappingChecks[{index}].status is invalid")
        requested_native_index = check.get("requestedNativeIndex")
        if requested_native_index is not None and (
            type(requested_native_index) is not int or requested_native_index < 0
        ):
            raise CaptureError(
                f"{name}.mappingChecks[{index}].requestedNativeIndex must be a non-negative integer or null"
            )
        committed_text = check.get("committedText")
        if committed_text is not None and (not isinstance(committed_text, str) or not committed_text):
            raise CaptureError(f"{name}.mappingChecks[{index}].committedText must be a non-empty string or null")
        if requested_native_index is not None and requested_native_index != check["expectedNativeIndex"]:
            raise CaptureError(
                f"{name}.mappingChecks[{index}].requestedNativeIndex does not match expectedNativeIndex"
            )
        if status in {"matched", "mismatch"}:
            if requested_native_index != check["expectedNativeIndex"]:
                raise CaptureError(
                    f"{name}.mappingChecks[{index}] must record the expected native selection request"
                )
            if committed_text is None:
                raise CaptureError(f"{name}.mappingChecks[{index}] requires committedText")
            candidate_text = case["candidates"][display_index]["text"]
            if (status == "matched") != (committed_text == candidate_text):
                raise CaptureError(f"{name}.mappingChecks[{index}].status disagrees with committedText")
            passed += status == "matched"
            errors += status == "mismatch"
        else:
            reason = check.get("reason")
            if not isinstance(reason, str) or not reason:
                raise CaptureError(f"{name}.mappingChecks[{index}].reason is required when unobservable")
            unobservable += 1
    return len(checks), passed, errors, unobservable


def _validate_case(case: Any, position: int) -> dict[str, Any]:
    name = f"cases[{position}]"
    if not isinstance(case, dict):
        raise CaptureError(f"{name} must be an object")
    case_id = _non_empty_string(case.get("id"), f"{name}.id")
    split = _non_empty_string(case.get("split"), f"{name}.split")
    kind = _non_empty_string(case.get("kind"), f"{name}.kind")
    unit_id = _non_empty_string(case.get("unitId"), f"{name}.unitId")
    input_text = _non_empty_string(case.get("input"), f"{name}.input")
    candidates = case.get("candidates")
    if not isinstance(candidates, list) or len(candidates) > MAX_CANDIDATES:
        raise CaptureError(f"{name}.candidates must contain 0..{MAX_CANDIDATES} items")
    seen: set[int] = set()
    for index, candidate in enumerate(candidates):
        candidate_name = f"{name}.candidates[{index}]"
        if not isinstance(candidate, dict):
            raise CaptureError(f"{candidate_name} must be an object")
        _non_empty_string(candidate.get("text"), f"{candidate_name}.text")
        native_index = candidate.get("nativeIndex")
        if type(native_index) is not int or native_index < 0:
            raise CaptureError(f"{candidate_name}.nativeIndex must be a non-negative integer")
        if native_index in seen:
            raise CaptureError(f"{name} contains duplicate nativeIndex {native_index}")
        seen.add(native_index)
    target = case.get("target")
    if not isinstance(target, (str, list, type(None))):
        raise CaptureError(f"{name}.target must be a string, array, or null")
    targets = [target] if isinstance(target, str) else target
    if targets is not None and (not targets or not all(isinstance(item, str) and item for item in targets)):
        raise CaptureError(f"{name}.target must contain non-empty strings")
    target_indices = case.get("targetNativeIndices", [])
    if not isinstance(target_indices, list) or any(type(item) is not int or item < 0 for item in target_indices):
        raise CaptureError(f"{name}.targetNativeIndices must contain non-negative integers")
    fallback = case.get("fallback")
    if fallback is not None and type(fallback) is not bool:
        raise CaptureError(f"{name}.fallback must be boolean or null")
    mapping_checks, mapping_passed, mapping_errors, mapping_unobservable = _validate_mapping_checks(case, name)
    return {
        **case,
        "id": case_id,
        "unitId": unit_id,
        "split": split,
        "kind": kind,
        "input": input_text,
        "targets": None if targets is None else frozenset(targets),
        "targetNativeIndices": set(target_indices),
        "fallback": fallback,
        "mappingChecks": mapping_checks,
        "mappingPassed": mapping_passed,
        "mappingErrors": mapping_errors,
        "mappingUnobservable": mapping_unobservable,
        "candidateSet": {(candidate["nativeIndex"], candidate["text"]) for candidate in candidates},
    }


def load_capture_object(value: Any, name: str = "<object>") -> dict[str, Any]:
    if not isinstance(value, dict):
        raise CaptureError(f"{name}: capture must be an object")
    manifest = value.get("manifest")
    cases = value.get("cases")
    if not isinstance(manifest, dict):
        raise CaptureError(f"{name}: manifest must be an object")
    for key in ("formatVersion", "datasetId", "datasetSha256"):
        if key not in manifest:
            raise CaptureError(f"{name}: manifest.{key} is required")
    if type(manifest["formatVersion"]) is not int or manifest["formatVersion"] != 1:
        raise CaptureError(f"{name}: unsupported formatVersion {manifest['formatVersion']!r}")
    _non_empty_string(manifest["datasetId"], f"{name}: manifest.datasetId")
    dataset_hash = _non_empty_string(manifest["datasetSha256"], f"{name}: manifest.datasetSha256")
    if len(dataset_hash) != 64 or any(char not in "0123456789abcdef" for char in dataset_hash):
        raise CaptureError(f"{name}: manifest.datasetSha256 must be a lowercase SHA-256")
    _non_empty_string(manifest.get("source"), f"{name}: manifest.source")
    configuration = manifest.get("configuration")
    if "configuration" in manifest and (
        not isinstance(configuration, dict) or type(configuration.get("autoCorrection")) is not bool
    ):
        raise CaptureError(f"{name}: manifest.configuration.autoCorrection must be a boolean")
    if not isinstance(cases, list) or not cases:
        raise CaptureError(f"{name}: cases must be a non-empty array")
    parsed = [_validate_case(case, index) for index, case in enumerate(cases)]
    ids = [case["id"] for case in parsed]
    if len(ids) != len(set(ids)):
        raise CaptureError(f"{name}: case ids must be unique")
    return {"manifest": manifest, "cases": {case["id"]: case for case in parsed}}


def load_capture(path: Path) -> dict[str, Any]:
    return load_capture_object(_read(path), str(path))


def verify_dataset(capture: dict[str, Any], dataset_path: Path) -> None:
    try:
        raw = dataset_path.read_bytes()
    except OSError as error:
        raise CaptureError(f"cannot read frozen dataset {dataset_path}: {error}") from error
    digest = hashlib.sha256(raw).hexdigest()
    manifest = capture["manifest"]
    if manifest["datasetSha256"] != digest:
        raise CaptureError(
            f"capture datasetSha256 does not match {dataset_path}: expected {digest}"
        )
    try:
        dataset = json.loads(raw)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise CaptureError(f"cannot parse frozen dataset {dataset_path}: {error}") from error
    if not isinstance(dataset, dict) or dataset.get("datasetId") != manifest["datasetId"]:
        raise CaptureError(f"capture datasetId does not match {dataset_path}")
    dataset_cases = dataset.get("cases")
    if not isinstance(dataset_cases, list) or not dataset_cases:
        raise CaptureError(f"frozen dataset {dataset_path} must contain a non-empty cases array")
    expected: dict[str, dict[str, Any]] = {}
    for position, case in enumerate(dataset_cases):
        if not isinstance(case, dict):
            raise CaptureError(f"frozen dataset cases[{position}] must be an object")
        case_id = _non_empty_string(case.get("id"), f"frozen dataset cases[{position}].id")
        if case_id in expected:
            raise CaptureError(f"frozen dataset contains duplicate case id {case_id}")
        expected[case_id] = case
    if set(expected) != set(capture["cases"]):
        raise CaptureError(f"capture case ids do not match frozen dataset {dataset_path}")
    for case_id, observed in capture["cases"].items():
        frozen = expected[case_id]
        for key in ("unitId", "split", "kind"):
            if frozen.get(key) != observed[key]:
                raise CaptureError(f"capture {case_id} {key} does not match frozen dataset")
        frozen_input = frozen.get("input")
        if not isinstance(frozen_input, str) or not frozen_input:
            raise CaptureError(f"frozen dataset {dataset_path} case {case_id} has an invalid input")
        if observed["input"] != frozen_input:
            raise CaptureError(f"capture {case_id} input does not match frozen dataset")
        frozen_target = frozen.get("target")
        if frozen_target is None:
            frozen_targets = None
        elif isinstance(frozen_target, str) and frozen_target:
            frozen_targets = frozenset((frozen_target,))
        elif isinstance(frozen_target, list) and frozen_target and all(
            isinstance(item, str) and item for item in frozen_target
        ):
            frozen_targets = frozenset(frozen_target)
        else:
            raise CaptureError(f"frozen dataset {dataset_path} case {case_id} has an invalid target")
        if frozen_targets != observed["targets"]:
            raise CaptureError(f"capture {case_id} target does not match frozen dataset")
        frozen_target_indices = frozen.get("targetNativeIndices", [])
        if not isinstance(frozen_target_indices, list) or any(
            type(item) is not int or item < 0 for item in frozen_target_indices
        ):
            raise CaptureError(f"frozen dataset {dataset_path} case {case_id} has invalid targetNativeIndices")
        if set(frozen_target_indices) != observed["targetNativeIndices"]:
            raise CaptureError(f"capture {case_id} targetNativeIndices do not match frozen dataset")


def _target_rank(case: dict[str, Any]) -> int | None:
    target_indices = case["targetNativeIndices"]
    targets = case["targets"]
    for rank, candidate in enumerate(case["candidates"]):
        if target_indices:
            if candidate["nativeIndex"] in target_indices:
                return rank
        elif targets is not None and candidate["text"] in targets:
            return rank
    return None


def _has_target(case: dict[str, Any]) -> bool:
    return case["targets"] is not None or bool(case["targetNativeIndices"])


def _metric_rows(cases: list[tuple[dict[str, Any], dict[str, Any]]]) -> list[dict[str, float]]:
    rows = []
    for baseline, variant in cases:
        if not _has_target(baseline):
            continue
        baseline_rank = _target_rank(baseline)
        variant_rank = _target_rank(variant)
        rows.append({
            "unit_id": baseline["unitId"],
            "baseline_available": float(baseline_rank is not None),
            "variant_available": float(variant_rank is not None),
            "baseline_top1": float(baseline_rank == 0),
            "variant_top1": float(variant_rank == 0),
            "baseline_top3": float(baseline_rank is not None and baseline_rank < 3),
            "variant_top3": float(variant_rank is not None and variant_rank < 3),
            "baseline_mrr": 0.0 if baseline_rank is None else 1.0 / (baseline_rank + 1),
            "variant_mrr": 0.0 if variant_rank is None else 1.0 / (variant_rank + 1),
        })
    return rows


def _mean(values: list[float]) -> float | None:
    return sum(values) / len(values) if values else None


def _metric_summary(rows: list[dict[str, float]]) -> dict[str, float | None]:
    return {
        "candidateAvailability": _mean([row["variant_available"] for row in rows]),
        "top1": _mean([row["variant_top1"] for row in rows]),
        "top3": _mean([row["variant_top3"] for row in rows]),
        "mrr": _mean([row["variant_mrr"] for row in rows]),
        "baselineCandidateAvailability": _mean([row["baseline_available"] for row in rows]),
        "baselineTop1": _mean([row["baseline_top1"] for row in rows]),
        "baselineTop3": _mean([row["baseline_top3"] for row in rows]),
        "baselineMrr": _mean([row["baseline_mrr"] for row in rows]),
    }


def _bootstrap_ci(rows: list[dict[str, Any]], rounds: int, seed: int) -> list[float] | None:
    if not rows or rounds <= 0:
        return None
    clusters: dict[str, list[float]] = {}
    for row in rows:
        clusters.setdefault(row["unit_id"], []).append(row["variant_top1"] - row["baseline_top1"])
    if len(clusters) < MIN_BOOTSTRAP_UNITS:
        return None
    cluster_values = list(clusters.values())
    rng = random.Random(seed)
    samples = []
    for _ in range(rounds):
        sampled = [cluster_values[rng.randrange(len(cluster_values))] for _ in range(len(cluster_values))]
        samples.append(_mean([difference for cluster in sampled for difference in cluster]))
    samples.sort()
    return [samples[int(0.025 * rounds)], samples[min(rounds - 1, int(0.975 * rounds))]]


def _group_report(
    pairs: list[tuple[dict[str, Any], dict[str, Any]]],
    rows: list[dict[str, Any]],
    bootstrap_rounds: int,
    seed: int,
) -> dict[str, Any]:
    differences = [row["variant_top1"] - row["baseline_top1"] for row in rows]
    return {
        "cases": len(pairs),
        "labeledCases": len(rows),
        **_metric_summary(rows),
        "pairedTop1Delta": _mean(differences),
        "pairedTop1DeltaBootstrap95": _bootstrap_ci(rows, bootstrap_rounds, seed),
        "bootstrapUnits": len({row["unit_id"] for row in rows}),
        "minimumBootstrapUnits": MIN_BOOTSTRAP_UNITS,
    }


def compare(baseline: dict[str, Any], variant: dict[str, Any], bootstrap_rounds: int, seed: int) -> dict[str, Any]:
    left_manifest = baseline["manifest"]
    right_manifest = variant["manifest"]
    for key in ("datasetId", "datasetSha256"):
        if left_manifest[key] != right_manifest[key]:
            raise CaptureError(f"captures use different {key}")
    left_configuration = left_manifest.get("configuration")
    right_configuration = right_manifest.get("configuration")
    if left_configuration != right_configuration:
        raise CaptureError("captures use different configuration or one capture lacks configuration")
    left_device = left_manifest.get("device")
    right_device = right_manifest.get("device")
    if (left_device is None) != (right_device is None):
        raise CaptureError("only one capture has device identity")
    device_comparable = left_device is not None
    if device_comparable:
        if not isinstance(left_device, dict) or not isinstance(right_device, dict):
            raise CaptureError("manifest.device must be an object")
        if left_device != right_device:
            raise CaptureError("captures use different device identity")
    left_cases = baseline["cases"]
    right_cases = variant["cases"]
    if set(left_cases) != set(right_cases):
        missing = sorted(set(left_cases) - set(right_cases))
        extra = sorted(set(right_cases) - set(left_cases))
        raise CaptureError(f"case sets differ: missing={missing} extra={extra}")

    pairs = []
    candidate_set_changes = 0
    mapping_errors = {"baseline": 0, "variant": 0}
    mapping_checks = {"baseline": 0, "variant": 0}
    mapping_passed = {"baseline": 0, "variant": 0}
    mapping_unobservable = {"baseline": 0, "variant": 0}
    fallback = 0
    fallback_observations = 0
    normal_changes = 0
    protected_changes = 0
    normal_count = 0
    protected_count = 0
    for case_id in sorted(left_cases):
        left = left_cases[case_id]
        right = right_cases[case_id]
        if (left["split"] != right["split"] or left["kind"] != right["kind"] or
                left["unitId"] != right["unitId"]):
            raise CaptureError(f"case metadata differs for {case_id}")
        if left["targets"] != right["targets"] or left["targetNativeIndices"] != right["targetNativeIndices"]:
            raise CaptureError(f"target metadata differs for {case_id}")
        if left["candidateSet"] != right["candidateSet"]:
            candidate_set_changes += 1
        mapping_errors["baseline"] += left["mappingErrors"]
        mapping_errors["variant"] += right["mappingErrors"]
        mapping_checks["baseline"] += left["mappingChecks"]
        mapping_checks["variant"] += right["mappingChecks"]
        mapping_passed["baseline"] += left["mappingPassed"]
        mapping_passed["variant"] += right["mappingPassed"]
        mapping_unobservable["baseline"] += left["mappingUnobservable"]
        mapping_unobservable["variant"] += right["mappingUnobservable"]
        if right["fallback"] is not None:
            fallback += int(right["fallback"])
            fallback_observations += 1
        left_top = left["candidates"][0]["text"] if left["candidates"] else None
        right_top = right["candidates"][0]["text"] if right["candidates"] else None
        if left["kind"] == "normal":
            normal_count += 1
            normal_changes += int(left_top != right_top)
        if left["kind"] == "protected":
            protected_count += 1
            protected_changes += int(left_top != right_top)
        pairs.append((left, right))

    quality_pairs = [(left, right) for left, right in pairs if _has_target(left)]
    all_rows = _metric_rows(quality_pairs)
    groups: dict[str, dict[str, Any]] = {}
    group_keys = sorted({(left["split"], left["kind"]) for left, _ in pairs})
    for index, (split, kind) in enumerate(group_keys):
        selected = [(left, right) for left, right in pairs if left["split"] == split and left["kind"] == kind]
        groups[f"{split}/{kind}"] = _group_report(
            selected,
            _metric_rows(selected),
            bootstrap_rounds,
            seed + index + 1,
        )
    return {
        "formatVersion": 1,
        "datasetId": left_manifest["datasetId"],
        "deviceComparable": device_comparable,
        "configurationComparable": left_configuration is not None,
        "cases": len(pairs),
        "metrics": _group_report(quality_pairs, all_rows, bootstrap_rounds, seed),
        "groups": groups,
        "candidateSetChangeRate": candidate_set_changes / len(pairs),
        "candidateSetChanges": candidate_set_changes,
        "normalTop1ChangeRate": normal_changes / normal_count if normal_count else None,
        "normalCases": normal_count,
        "protectedTop1ChangeRate": protected_changes / protected_count if protected_count else None,
        "protectedCases": protected_count,
        "variantFallbackRate": fallback / fallback_observations if fallback_observations else None,
        "variantFallbackObservations": fallback_observations,
        "mappingErrors": mapping_errors,
        "mappingChecks": mapping_checks,
        "mappingPassed": mapping_passed,
        "mappingUnobservable": mapping_unobservable,
        "bootstrapRounds": bootstrap_rounds,
        "bootstrapSeed": seed,
    }


def _write(path: Path, value: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("variant", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--bootstrap-rounds", type=int, default=DEFAULT_BOOTSTRAP)
    parser.add_argument("--seed", type=int, default=20261224)
    parser.add_argument("--dataset", type=Path, required=True,
                        help="frozen dataset file whose SHA-256 must match both capture manifests")
    args = parser.parse_args()
    if args.bootstrap_rounds < 0:
        parser.error("--bootstrap-rounds must be non-negative")
    try:
        baseline = load_capture(args.baseline)
        variant = load_capture(args.variant)
        verify_dataset(baseline, args.dataset)
        verify_dataset(variant, args.dataset)
        for label, capture in (("baseline", baseline), ("variant", variant)):
            device = capture["manifest"].get("device")
            if not isinstance(device, dict) or any(key not in device for key in ("tag", "api", "model", "abi")):
                raise CaptureError(f"{label} capture requires manifest.device with tag, api, model, and abi")
            if not isinstance(device["tag"], str) or not device["tag"]:
                raise CaptureError(f"{label} capture manifest.device.tag must be a non-empty string")
            if type(device["api"]) is not int or device["api"] < 1:
                raise CaptureError(f"{label} capture manifest.device.api must be a positive integer")
            for key in ("model", "abi"):
                if not isinstance(device[key], str) or not device[key]:
                    raise CaptureError(f"{label} capture manifest.device.{key} must be a non-empty string")
        result = compare(baseline, variant, args.bootstrap_rounds, args.seed)
    except CaptureError as error:
        parser.error(str(error))
    _write(args.output, result)
    print(f"Compared {result['cases']} paired captures; wrote {args.output}")


if __name__ == "__main__":
    main()
