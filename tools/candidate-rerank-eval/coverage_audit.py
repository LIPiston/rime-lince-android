#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Parse an isolated LC1 coverage audit stream into a versioned coverage report.

The raw stream is produced by the native diagnostic entry point
``Native.auditCorrectionCoverage`` on a disposable device profile. This tool only
summarizes it: it never mutates a live session, never re-runs the audit and never
treats an unknown or unobservable row as proof of coverage.

Wire format (version 1, one block per case):

``C1A<TAB>format=1<TAB>datasetId=...<TAB>datasetSha256=...``
``#CASE<TAB>id<TAB>input<TAB>kind<TAB>split<TAB>schema``
``COV1``
``key=value``   header, values may be escaped
``R<TAB>realIndex<TAB>kind<TAB>realText<TAB>realComment<TAB>probeIndex<TAB>probeStart``
``  <TAB>probeEnd<TAB>probeWeight<TAB>probeComment<TAB>oracleStatus<TAB>oracleCommit``
``  <TAB>oracleRemaining<TAB>reason``
``#UNSUPPORTED<TAB>schema=...<TAB>input=...``
``SUMMARY<TAB>cases=...<TAB>rows=...<TAB>key=value ...``
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import sys
from pathlib import Path
from typing import Any


ROOT = Path(__file__).resolve().parents[2]

COVERAGE_KINDS = (
    "complete", "prefix", "missing", "missing-metadata", "invalid-metadata",
    "duplicate", "truncated-unknown", "timeout", "stale", "unavailable",
)
ORACLE_STATUSES = (
    "verified-complete", "verified-partial", "verified-mismatch",
    "missing-oracle", "ambiguous-oracle", "unknown-truncated", "oracle-error",
    "oracle-candidate-changed", "oracle-select-failed", "timeout",
    "unavailable", "not-run", "stale",
)


class CoverageAuditError(ValueError):
    """Malformed or inconsistent coverage audit stream."""


def decode_field(value: str) -> str:
    """Decode the native escaping (backslash, t, n, r and \\xNN)."""
    output: list[str] = []
    index = 0
    length = len(value)
    while index < length:
        char = value[index]
        if char != "\\":
            output.append(char)
            index += 1
            continue
        index += 1
        if index >= length:
            raise CoverageAuditError(f"trailing escape in {value!r}")
        escape = value[index]
        if escape == "\\":
            output.append("\\")
            index += 1
        elif escape == "t":
            output.append("\t")
            index += 1
        elif escape == "n":
            output.append("\n")
            index += 1
        elif escape == "r":
            output.append("\r")
            index += 1
        elif escape == "x":
            index += 1
            if index + 2 > length:
                raise CoverageAuditError(f"bad \\x escape in {value!r}")
            output.append(chr(int(value[index:index + 2], 16)))
            index += 2
        else:
            raise CoverageAuditError(f"bad escape in {value!r}")
    return "".join(output)


def encode_field(value: str) -> str:
    out = []
    for char in value:
        if char == "\\":
            out.append("\\\\")
        elif char == "\t":
            out.append("\\t")
        elif char == "\n":
            out.append("\\n")
        elif char == "\r":
            out.append("\\r")
        elif ord(char) < 0x20 or ord(char) == 0x7f:
            out.append("\\x" + format(ord(char), "02x"))
        else:
            out.append(char)
    return "".join(out)


def parse_lines(lines: list[str]) -> dict[str, Any]:
    if not lines:
        raise CoverageAuditError("empty audit stream")
    head = lines[0]
    if not head.startswith("C1A\t"):
        raise CoverageAuditError(f"missing C1A stream header: {head!r}")
    header_fields = [field for field in head.split("\t") if field != ""]
    if not header_fields:
        raise CoverageAuditError("empty C1A stream header")
    manifest: dict[str, str] = {}
    for field in header_fields[1:]:
        if "=" not in field:
            raise CoverageAuditError(f"bad C1A header field: {field!r}")
        key, value = field.split("=", 1)
        manifest[key] = value
    if manifest.get("format") != "1":
        raise CoverageAuditError(f"unsupported C1A format: {manifest.get('format')!r}")

    cases: list[dict[str, Any]] = []
    unsupported: list[dict[str, str]] = []
    summary: dict[str, str] = {}
    index = 1
    while index < len(lines):
        line = lines[index]
        if not line:
            index += 1
            continue
        if line.startswith("#CASE\t"):
            fields = line.split("\t")
            if len(fields) != 6:
                raise CoverageAuditError(f"bad #CASE line: {line!r}")
            case: dict[str, Any] = {
                "id": fields[1], "input": fields[2], "kind": fields[3],
                "split": fields[4], "schema": fields[5],
                "status": None, "reason": None, "headers": {}, "rows": [],
            }
            index += 1
            if index >= len(lines) or lines[index] != "COV1":
                raise CoverageAuditError(f"#CASE {case['id']} without COV1")
            index += 1
            while index < len(lines) and not lines[index].startswith("R\t"):
                head_line = lines[index]
                equals = head_line.find("=")
                if equals <= 0:
                    raise CoverageAuditError(f"bad header for {case['id']}: {head_line!r}")
                case["headers"][head_line[:equals]] = decode_field(head_line[equals + 1:])
                index += 1
            while index < len(lines) and lines[index].startswith("R\t"):
                line = lines[index]
                fields = line.split("\t")
                if len(fields) != 14:
                    raise CoverageAuditError(f"bad row for {case['id']}: {line!r}")
                try:
                    real_index = int(fields[1])
                    probe_index = int(fields[5])
                    probe_start = int(fields[6]) if fields[6] else None
                    probe_end = int(fields[7]) if fields[7] else None
                    probe_weight = float(fields[8]) if fields[8] else None
                except ValueError as error:
                    raise CoverageAuditError(f"bad numeric field in row: {line!r}") from error
                kind = fields[2]
                if kind not in COVERAGE_KINDS:
                    raise CoverageAuditError(f"unknown coverage kind {kind!r}")
                oracle_status = fields[10]
                if oracle_status not in ORACLE_STATUSES:
                    raise CoverageAuditError(f"unknown oracle status {oracle_status!r}")
                input_bytes = len(case["input"].encode("utf-8"))
                if kind in ("complete", "prefix"):
                    if probe_index < 0 or probe_start != 0 or probe_end is None or \
                            probe_weight is None or not math.isfinite(probe_weight):
                        raise CoverageAuditError(f"bad LC1 metadata for {kind} row: {line!r}")
                    if probe_weight <= -10000 or probe_weight > 0:
                        raise CoverageAuditError(f"out-of-range LC1 weight: {line!r}")
                    if probe_end <= 0 or probe_end > input_bytes:
                        raise CoverageAuditError(f"LC1 end outside raw input bytes: {line!r}")
                    if kind == "complete" and probe_end != input_bytes:
                        raise CoverageAuditError(f"complete row end != input bytes: {line!r}")
                    if kind == "prefix" and probe_end >= input_bytes:
                        raise CoverageAuditError(f"prefix row end not below input bytes: {line!r}")
                elif kind in ("missing-metadata", "invalid-metadata") and probe_index < 0:
                    raise CoverageAuditError(f"{kind} row without probe index: {line!r}")
                case["rows"].append({
                    "realIndex": real_index, "kind": kind,
                    "realText": decode_field(fields[3]),
                    "realComment": decode_field(fields[4]),
                    "probeIndex": probe_index,
                    "probeStart": probe_start, "probeEnd": probe_end,
                    "probeWeight": probe_weight,
                    "probeComment": decode_field(fields[9]),
                    "oracleStatus": oracle_status,
                    "oracleCommit": decode_field(fields[11]),
                    "oracleRemaining": decode_field(fields[12]),
                    "reason": decode_field(fields[13]),
                })
                index += 1
            if not case["headers"].get("status"):
                raise CoverageAuditError(f"#CASE {case['id']} without status header")
            case["status"] = case["headers"]["status"]
            case["reason"] = case["headers"].get("reason", "")
            cases.append(case)
            continue
        if line.startswith("#GATE\t"):
            # Diagnostic-gate refusal block: an ordinary call before enabling the
            # audit is recorded but produces no candidate rows. Skip its header block.
            if line != "#GATE\tdisabled":
                raise CoverageAuditError(f"unexpected #GATE line: {line!r}")
            index += 1
            while index < len(lines) and lines[index] != "COV1":
                index += 1
            if index < len(lines):
                index += 1  # COV1
            while index < len(lines) and not lines[index].startswith("R\t") and \
                    not lines[index].startswith("#") and not lines[index].startswith("SUMMARY"):
                index += 1
            continue
        if line.startswith("#UNSUPPORTED\t"):
            fields = line.split("\t")
            if len(fields) != 3:
                raise CoverageAuditError(f"bad #UNSUPPORTED line: {line!r}")
            block = {}
            for field in fields[1:]:
                if "=" not in field:
                    raise CoverageAuditError(f"bad #UNSUPPORTED field: {field!r}")
                key, value = field.split("=", 1)
                block[key] = value
            unsupported.append(block)
            index += 1
            # A refused schema may still emit its refusal header block, but never rows.
            if index < len(lines) and lines[index] == "COV1":
                index += 1
                while index < len(lines) and not lines[index].startswith("#") and \
                        not lines[index].startswith("SUMMARY"):
                    if lines[index].startswith("R\t"):
                        raise CoverageAuditError("unsupported block must not contain rows")
                    index += 1
            continue
        if line.startswith("SUMMARY\t"):
            for field in line.split("\t")[1:]:
                if "=" in field:
                    key, value = field.split("=", 1)
                    summary[key] = value
            index += 1
            continue
        raise CoverageAuditError(f"unexpected audit line: {line!r}")

    if not cases:
        raise CoverageAuditError("no audited cases found")
    for case in cases:
        rows = case["rows"]
        expected = range(len(rows))
        actual = [row["realIndex"] for row in rows]
        if actual != list(expected):
            raise CoverageAuditError(
                f"{case['id']}: native indices must be the bounded real scan 0..n-1, got {actual}")
    return {"manifest": manifest, "cases": cases, "unsupported": unsupported, "summary": summary}


def _int_header(headers: dict[str, str], key: str) -> int:
    try:
        return int(headers.get(key, "0"))
    except ValueError as error:
        raise CoverageAuditError(f"non-numeric header {key}") from error


def summarize(stream: dict[str, Any]) -> dict[str, Any]:
    by_schema: dict[str, Any] = {}
    violations: list[dict[str, str]] = []

    def schema_bucket(schema: str) -> dict[str, Any]:
        if schema not in by_schema:
            by_schema[schema] = {
                "cases": 0, "rows": 0,
                "kindCounts": {}, "oracleCounts": {},
                "full": 0, "partial": 0, "unknown": 0,
                "fullVerified": 0, "fullContradicted": [], "fullUnobservable": [],
                "partialVerified": 0, "partialContradicted": [],
                "realTruncatedCases": 0, "probeTruncatedCases": 0,
                "oracleTruncatedCases": 0, "probeOrOracleTruncatedCases": 0,
                "timeoutCases": 0,
                "optionParity": True, "menuDiff": {},
                "sessionUnchanged": True, "commitConserved": True,
            }
        return by_schema[schema]

    for case in stream["cases"]:
        bucket = schema_bucket(case["schema"])
        bucket["cases"] += 1
        headers = case["headers"]
        if headers.get("sessionUnchanged") != "1":
            bucket["sessionUnchanged"] = False
            violations.append({"case": case["id"], "kind": "session-changed"})
        if headers.get("commitConserved") != "1":
            bucket["commitConserved"] = False
            violations.append({"case": case["id"], "kind": "commit-not-conserved"})
        if headers.get("probeOptionParity") != "1":
            bucket["optionParity"] = False
            violations.append({"case": case["id"], "kind": "probe-option-parity"})
        if headers.get("oracleOptionParity") != "1":
            bucket["optionParity"] = False
            violations.append({"case": case["id"], "kind": "oracle-option-parity"})
        if headers.get("realTruncated") == "1":
            bucket["realTruncatedCases"] += 1
        if headers.get("probeTruncated") == "1":
            bucket["probeTruncatedCases"] += 1
        if headers.get("oracleTruncated") == "1":
            bucket["oracleTruncatedCases"] += 1
        if headers.get("probeTruncated") == "1" or headers.get("oracleTruncated") == "1":
            bucket["probeOrOracleTruncatedCases"] += 1
        if case["status"] == "timeout":
            bucket["timeoutCases"] += 1
        for key in ("realVsProbeMenuDiff", "realVsOracleMenuDiff"):
            if key in headers:
                bucket["menuDiff"][key] = headers[key]
        for row in case["rows"]:
            bucket["rows"] += 1
            kind = row["kind"]
            bucket["kindCounts"][kind] = bucket["kindCounts"].get(kind, 0) + 1
            bucket["oracleCounts"][row["oracleStatus"]] = bucket["oracleCounts"].get(row["oracleStatus"], 0) + 1
            if kind == "complete":
                bucket["full"] += 1
                status = row["oracleStatus"]
                if status == "verified-complete":
                    bucket["fullVerified"] += 1
                elif status in ("verified-partial", "verified-mismatch", "missing-oracle",
                                "ambiguous-oracle", "oracle-candidate-changed",
                                "oracle-select-failed", "oracle-error"):
                    bucket["fullContradicted"].append(
                        {"case": case["id"], "nativeIndex": row["realIndex"],
                         "realText": row["realText"], "oracleStatus": status})
                else:
                    bucket["fullUnobservable"].append(
                        {"case": case["id"], "nativeIndex": row["realIndex"],
                         "realText": row["realText"], "oracleStatus": status})
            elif kind == "prefix":
                bucket["partial"] += 1
                if row["oracleStatus"] == "verified-partial":
                    bucket["partialVerified"] += 1
                elif row["oracleStatus"] == "verified-complete":
                    bucket["partialContradicted"].append(
                        {"case": case["id"], "nativeIndex": row["realIndex"],
                         "realText": row["realText"], "oracleStatus": row["oracleStatus"]})
            elif kind in ("truncated-unknown", "timeout", "stale", "unavailable"):
                bucket["unknown"] += 1
    for bucket in by_schema.values():
        bucket["unknownKindCount"] = sum(
            count for kind, count in bucket["kindCounts"].items()
            if kind in ("truncated-unknown", "timeout", "stale", "unavailable"))
        bucket["fullContradictedCount"] = len(bucket["fullContradicted"])
        bucket["fullUnobservableCount"] = len(bucket["fullUnobservable"])
        bucket["partialContradictedCount"] = len(bucket["partialContradicted"])
        bucket["fullFalsePositiveCount"] = bucket["fullContradictedCount"]
        bucket["partialFalsePositiveCount"] = bucket["partialContradictedCount"]
        bucket["unobservableCount"] = bucket["fullUnobservableCount"]
        bucket["verifiedCompleteCount"] = bucket["fullVerified"]
    return {
        "formatVersion": 1,
        "auditFormatVersion": int(stream["manifest"].get("format", "1")),
        "datasetId": stream["manifest"].get("datasetId"),
        "datasetSha256": stream["manifest"].get("datasetSha256"),
        "cases": len(stream["cases"]),
        "unsupported": stream["unsupported"],
        "bySchema": by_schema,
        "violations": violations,
        "note": "Unknown, contradicted and unobservable rows are never counted as coverage proof.",
    }


def report(lines: list[str], dataset: Path | None = None) -> dict[str, Any]:
    stream = parse_lines(lines)
    if dataset is not None:
        if stream["manifest"].get("datasetSha256") != hashlib.sha256(dataset.read_bytes()).hexdigest():
            raise CoverageAuditError("dataset SHA-256 does not match the frozen seed file")
    result = summarize(stream)
    result["streamSha256"] = hashlib.sha256("\n".join(lines).encode("utf-8")).hexdigest()
    result["streamSummary"] = stream["summary"]
    # Per-candidate rows are preserved so the versioned report is self-contained;
    # the raw C1A stream remains the primary evidence.
    result["casesDetail"] = [
        {
            "id": case["id"], "input": case["input"], "kind": case["kind"],
            "split": case["split"], "schema": case["schema"],
            "status": case["status"], "reason": case["reason"],
            "headers": case["headers"], "rows": case["rows"],
        }
        for case in stream["cases"]
    ]
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="raw C1A coverage audit TSV")
    parser.add_argument("--dataset", type=Path, help="frozen seed JSON to check SHA-256 against")
    parser.add_argument("--output", type=Path, help="host path for the versioned JSON report")
    args = parser.parse_args()
    try:
        lines = args.input.read_text(encoding="utf-8").splitlines()
        result = report(lines, args.dataset)
    except (OSError, CoverageAuditError, UnicodeDecodeError) as error:
        print(f"coverage audit failed: {error}", file=sys.stderr)
        return 1
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
        print(f"Saved coverage report to {args.output}")
    else:
        print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
