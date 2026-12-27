#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Compare a lince-correction-usage-v2/v3 export with the production host replay.

The production Kotlin search supplies variants; the native Engine competition
(compiled from direct-rime sources) supplies original/corrected menus and
candidateUsage observations. Default output is aggregate only. Per-example
output requires --details and any report file must stay under ignored build/ or
docs/testing/ because it contains private selection text.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import statistics
import subprocess
import sys
from pathlib import Path

import usage_report as report

REPLAY_PROTOCOL = "engine-replay-v2"
PROFILE_PURPOSE = "lince-correction-eval-disposable"
REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_PLUGINS = Path("/usr/lib/rime-plugins")
OUTPUT_ROOTS = (REPO_ROOT / "build", REPO_ROOT / "docs/testing")
POSITION_BUCKETS = ("0", "1-2", "3-9", "10+")
POSITION_FIRST_ORDER = POSITION_BUCKETS + ("none",)
MATRIX_ORDER = ("both_true", "observed_only", "replay_only", "both_false")
LOCATION_ORDER = ("correction_only", "original_only", "both", "absent")


class ReplayError(ValueError):
    """Invalid replay input, output or local evidence target."""


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise ReplayError(message)


def read_profile_marker(profile: Path) -> dict:
    marker_path = profile / "user" / ".correction-eval-profile.json"
    try:
        text = marker_path.read_text(encoding="utf-8")
    except OSError as error:
        raise ReplayError(f"refusing profile without readable disposable marker: {error}") from error
    except UnicodeDecodeError as error:
        raise ReplayError("profile marker is not valid UTF-8") from error
    try:
        marker = json.loads(text)
    except json.JSONDecodeError as error:
        raise ReplayError(f"profile marker is not valid JSON: {error.msg}") from error
    _require(isinstance(marker, dict) and marker.get("purpose") == PROFILE_PURPOSE,
             "refusing profile not created by prepare_profile.py")
    return marker


def check_private_output(path: Path) -> Path:
    resolved = path.expanduser().resolve()
    for root in OUTPUT_ROOTS:
        try:
            resolved.relative_to(root.resolve())
            return resolved
        except ValueError:
            continue
    raise ReplayError("refusing to write per-example output outside ignored build/ or docs/testing/")


def write_private_output(path: Path, payload: dict) -> Path:
    target = check_private_output(path)
    _require(not target.exists(), f"refusing to overwrite existing output: {path}")
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return target


def _finite_float(value: str, label: str) -> float:
    try:
        number = float(value)
    except ValueError as error:
        raise ReplayError(f"{label}: expected number") from error
    _require(math.isfinite(number) and number >= 0, f"{label}: expected finite non-negative number")
    return number


def _decode_wire_text(value: str, label: str) -> str:
    try:
        payload = bytes.fromhex(value)
        return payload.decode("utf-8")
    except (ValueError, UnicodeDecodeError) as error:
        raise ReplayError(f"{label}: expected hex-encoded UTF-8 text") from error


def parse_variants_output(text: str, raws: list[str]) -> dict[str, dict]:
    expected = set(raws)
    blocks: dict[str, dict] = {}
    current = None
    for line_number, line in enumerate(text.splitlines(), 1):
        if line == "":
            continue
        fields = line.split("\t")
        tag = fields[0]
        if tag == "RAW":
            _require(len(fields) == 3, f"variants line {line_number}: RAW needs 3 fields")
            raw = fields[1]
            _require(raw in expected, f"variants line {line_number}: RAW spelling was not requested")
            _require(raw not in blocks, f"variants line {line_number}: duplicate RAW block")
            current = {
                "search_ms": _finite_float(fields[2], f"variants line {line_number} search_ms"),
                "variants": [],
                "seen": set(),
            }
            blocks[raw] = current
        elif tag == "VAR":
            _require(current is not None, f"variants line {line_number}: VAR outside RAW block")
            _require(len(fields) == 3, f"variants line {line_number}: VAR needs 3 fields")
            spelling = fields[1]
            _require(report.SPELLING.fullmatch(spelling) is not None and len(spelling) <= 64,
                     f"variants line {line_number}: invalid variant spelling")
            _finite_float(fields[2], f"variants line {line_number} edit cost")
            _require(spelling not in current["seen"],
                     f"variants line {line_number}: duplicate variant spelling")
            current["seen"].add(spelling)
            current["variants"].append((spelling, fields[2]))
        elif tag == "END":
            _require(len(fields) == 1 and current is not None,
                     f"variants line {line_number}: END outside RAW block")
            del current["seen"]
            current = None
        else:
            raise ReplayError(f"variants line {line_number}: unexpected tag {tag!r}")
    _require(current is None, "variants output ended inside a RAW block")
    missing = expected - blocks.keys()
    extra = blocks.keys() - expected
    _require(not missing and not extra,
             f"variants blocks do not match requested raws (missing {len(missing)}, extra {len(extra)})")
    return blocks


def run_production_search(java: str, variants_jar: Path, prior: Path | None,
                          raws: list[str]) -> dict[str, dict]:
    command = [java, "-cp", str(variants_jar),
               "org.fcitx.fcitx5.android.core.VariantsKt"]
    if prior is not None:
        command.append(str(prior))
    try:
        result = subprocess.run(command, input="\n".join(raws) + "\n", text=True,
                                encoding="utf-8", capture_output=True)
    except OSError as error:
        raise ReplayError(f"cannot run production search: {error}") from error
    if result.returncode != 0:
        raise ReplayError(f"production search failed (exit {result.returncode}): "
                          f"{result.stderr.strip()[-800:]}")
    return parse_variants_output(result.stdout, raws)


def variants_to_replay_input(raws: list[str], variants: dict[str, dict],
                             prefix_penalty_cost: float = 0.0) -> str:
    lines = []
    for raw in raws:
        lines.append(raw)
        for spelling, cost in variants[raw]["variants"]:
            added = prefix_penalty_cost if raw.startswith(spelling) and raw != spelling else 0.0
            lines.append(f"{spelling}\t{float(cost) + added:.8g}")
        lines.append("END")
    return "\n".join(lines) + "\n"


def _validate_usage(items: list[str], raw: str, expected_index: str, *, enter: bool) -> None:
    if not items:
        return
    _require(len(items) == 8, "candidateUsage line needs 8 fields")
    _require(items[0] == raw, "candidateUsage raw field mismatch")
    _require(items[3] == expected_index, "candidateUsage candidate index mismatch")
    _require(items[4] in ("0", "1"), "candidateUsage offered flag must be 0 or 1")
    offered = items[4] == "1"
    _require(offered == bool(items[5]) == bool(items[6]),
             "candidateUsage offered flag/top correction fields disagree")
    if not offered:
        _require(items[2] == "", "candidateUsage chose a correction while not offered")
    if enter:
        _require(items[1] == raw and items[2] == "",
                 "candidateUsageEnter must keep raw text without correction")


def parse_replay_output(text: str, raws: list[str]) -> tuple[dict[str, dict], dict]:
    expected = set(raws)
    blocks: dict[str, dict] = {}
    model_lines: list[str] = []
    protocol_seen = False
    current = None
    errors: list[str] = []
    for line_number, line in enumerate(text.splitlines(), 1):
        if line == "":
            continue
        tag = line.split("\t", 1)[0]
        if tag == "MODEL_MAP":
            _require(not protocol_seen, "replay output has MODEL_MAP after PROTOCOL")
            _require(line.startswith("MODEL_MAP\t"), "replay output: malformed MODEL_MAP")
            model_lines.append(line)
            continue
        if tag == "PROTOCOL":
            _require(not protocol_seen, "replay output has duplicate PROTOCOL")
            fields = line.split("\t")
            _require(len(fields) == 2, "replay output: malformed PROTOCOL line")
            _require(fields[1] == REPLAY_PROTOCOL,
                     f"unsupported replay protocol {fields[1]!r}; expected {REPLAY_PROTOCOL}")
            protocol_seen = True
            continue
        _require(protocol_seen,
                 f"replay output has data before PROTOCOL {REPLAY_PROTOCOL} "
                 "(stale/fixed-position replay rejected)")
        if tag == "ERR":
            errors.append(line)
            continue
        if tag == "RAW":
            _require(current is None, f"replay line {line_number}: RAW before previous END")
            _require(len(line.split("\t")) == 3, f"replay line {line_number}: RAW needs 3 fields")
            _, encoded_raw, milliseconds = line.split("\t")
            raw = _decode_wire_text(encoded_raw, f"replay line {line_number} RAW spelling")
            _require(raw in expected, f"replay line {line_number}: RAW spelling was not requested")
            _require(raw not in blocks, f"replay line {line_number}: duplicate RAW block")
            current = {
                "raw": raw,
                "action_ms": _finite_float(milliseconds, f"replay line {line_number} action_ms"),
                "state": None,
                "orig": [],
                "menu": [],
                "usage0": None,
                "enter": None,
                "usage": {},
                "line": line_number,
            }
        elif tag == "STATE":
            _require(current is not None, f"replay line {line_number}: STATE outside RAW block")
            fields = line.split("\t")
            _require(len(fields) == 5, f"replay line {line_number}: STATE needs 5 fields")
            try:
                current["state"] = tuple(int(field) for field in fields[1:])
            except ValueError as error:
                raise ReplayError(f"replay line {line_number}: STATE fields must be integers") from error
        elif tag in ("ORIG", "MENU"):
            _require(current is not None, f"replay line {line_number}: {tag} outside RAW block")
            fields = line.split("\t")
            _require(len(fields) == 3, f"replay line {line_number}: malformed {tag}")
            text_field = _decode_wire_text(fields[1], f"replay line {line_number} {tag} text")
            comment = _decode_wire_text(fields[2], f"replay line {line_number} {tag} comment")
            key = "orig" if tag == "ORIG" else "menu"
            current[key].append((text_field, comment))
        elif tag == "USAGE0":
            _require(current is not None, f"replay line {line_number}: USAGE0 outside RAW block")
            _require(current["usage0"] is None, f"replay line {line_number}: duplicate USAGE0")
            items = [_decode_wire_text(item, f"replay line {line_number} USAGE0 field")
                     for item in line.split("\t")[1:]]
            _validate_usage(items, current["raw"], "0", enter=False)
            current["usage0"] = items
        elif tag == "ENTERUSE":
            _require(current is not None, f"replay line {line_number}: ENTERUSE outside RAW block")
            _require(current["enter"] is None, f"replay line {line_number}: duplicate ENTERUSE")
            items = [_decode_wire_text(item, f"replay line {line_number} ENTERUSE field")
                     for item in line.split("\t")[1:]]
            _validate_usage(items, current["raw"], "-1", enter=True)
            current["enter"] = items
        elif tag == "USAGE":
            _require(current is not None, f"replay line {line_number}: USAGE outside RAW block")
            fields = line.split("\t")
            _require(len(fields) in (2, 10), f"replay line {line_number}: USAGE field count")
            try:
                index = int(fields[1])
            except ValueError as error:
                raise ReplayError(f"replay line {line_number}: USAGE index must be integer") from error
            _require(index >= 0, f"replay line {line_number}: USAGE index must be non-negative")
            _require(index not in current["usage"], f"replay line {line_number}: duplicate USAGE index")
            items = [_decode_wire_text(item, f"replay line {line_number} USAGE field")
                     for item in fields[2:]]
            _validate_usage(items, current["raw"], str(index), enter=False)
            current["usage"][index] = items
        elif tag == "END":
            _require(current is not None, f"replay line {line_number}: END outside RAW block")
            _require(current["state"] is not None, "replay block missing STATE")
            _require(current["usage0"] is not None, "replay block missing USAGE0")
            _require(current["enter"] is not None, "replay block missing ENTERUSE")
            blocks[current["raw"]] = current
            current = None
        else:
            raise ReplayError(f"replay line {line_number}: unexpected tag {tag!r}")
    _require(protocol_seen,
             f"replay output missing PROTOCOL {REPLAY_PROTOCOL} (stale/fixed-position replay rejected)")
    _require(current is None, "replay output ended inside a RAW block")
    if errors:
        raise ReplayError(f"replay reported {len(errors)} ERR line(s): {errors[0]}")
    missing = expected - blocks.keys()
    extra = blocks.keys() - expected
    _require(not missing and not extra,
             f"replay blocks do not match requested raws (missing {len(missing)}, extra {len(extra)})")
    return blocks, {"protocol": REPLAY_PROTOCOL, "model_lines": model_lines}


def run_replay(binary: Path, profile: Path, plugins: Path, replay_input: str,
               raws: list[str]) -> tuple[dict[str, dict], dict]:
    read_profile_marker(profile)
    try:
        result = subprocess.run(
            [str(binary), str(profile / "shared"), str(profile / "user"), str(plugins)],
            input=replay_input, text=True, encoding="utf-8", capture_output=True)
    except OSError as error:
        raise ReplayError(f"cannot run replay binary: {error}") from error
    if result.returncode != 0:
        raise ReplayError(f"replay exited {result.returncode}: {result.stderr.strip()[-800:]}")
    return parse_replay_output(result.stdout, raws)


def replay_offered(block: dict) -> bool:
    usage = block["usage0"]
    return len(usage) >= 5 and usage[4] == "1"


def is_correction(comment: str) -> bool:
    return comment.startswith("纠错")


def first_correction_position(block: dict) -> int | None:
    for index, (_, comment) in enumerate(block["menu"]):
        if is_correction(comment):
            return index
    return None


def correction_visible_on_first_screen(block: dict, position: int | None) -> bool:
    if position is None or block["state"] is None:
        return False
    page = block["state"][2]
    visible_count = block["state"][3]
    return page == 0 and position < visible_count


def correction_text_visible_on_first_screen(block: dict, chosen: str) -> bool:
    return any(text == chosen and is_correction(comment) and
               correction_visible_on_first_screen(block, index)
               for index, (text, comment) in enumerate(block["menu"]))


def prefix_penalty_summary(rows: list[dict], baseline: dict[str, dict],
                           penalized: dict[str, dict]) -> dict:
    summary = {
        "prefix_top": {"rows": 0, "selections": 0, "visible_baseline": 0,
                       "visible_penalized": 0, "removed_from_first_screen": 0},
        "accepted_prefix_target": {"rows": 0, "selections": 0, "visible_baseline": 0,
                                   "visible_penalized": 0, "lost_from_first_screen": 0},
        "kept_prefix_top": {"rows": 0, "selections": 0, "visible_baseline": 0,
                            "visible_penalized": 0, "removed_from_first_screen": 0},
    }
    for row in rows:
        relation = report.raw_relation(row["rawPinyin"], row["topCorrectionPinyin"])
        base = baseline[row["rawPinyin"]]
        changed = penalized[row["rawPinyin"]]
        base_position = first_correction_position(base)
        changed_position = first_correction_position(changed)
        base_visible = correction_visible_on_first_screen(base, base_position)
        changed_visible = correction_visible_on_first_screen(changed, changed_position)
        if relation == "prefix_truncation":
            target = summary["prefix_top"]
            target["rows"] += 1
            target["selections"] += row["count"]
            target["visible_baseline"] += row["count"] if base_visible else 0
            target["visible_penalized"] += row["count"] if changed_visible else 0
            target["removed_from_first_screen"] += row["count"] if base_visible and not changed_visible else 0
            if row["correctionOutcome"] == "kept_original_over_correction":
                kept = summary["kept_prefix_top"]
                kept["rows"] += 1
                kept["selections"] += row["count"]
                kept["visible_baseline"] += row["count"] if base_visible else 0
                kept["visible_penalized"] += row["count"] if changed_visible else 0
                kept["removed_from_first_screen"] += row["count"] if base_visible and not changed_visible else 0
        selected_prefix = (
            row["correctionOutcome"] == "accepted_correction" and
            report.raw_relation(row["rawPinyin"], row["correctedPinyin"]) == "prefix_truncation"
        )
        if selected_prefix:
            target = summary["accepted_prefix_target"]
            target["rows"] += 1
            target["selections"] += row["count"]
            base_visible = correction_text_visible_on_first_screen(base, row["chosenText"])
            changed_visible = correction_text_visible_on_first_screen(changed, row["chosenText"])
            target["visible_baseline"] += row["count"] if base_visible else 0
            target["visible_penalized"] += row["count"] if changed_visible else 0
            target["lost_from_first_screen"] += row["count"] if base_visible and not changed_visible else 0
    return summary


def render_prefix_penalty(cost: float, summary: dict) -> list[str]:
    lines = [f"Prefix-truncation penalty experiment: added edit cost={cost:g}"]
    for key, label in (("prefix_top", "all rows whose observed top correction is a raw prefix"),
                       ("kept_prefix_top", "kept-original rows in that group"),
                       ("accepted_prefix_target", "accepted prefix-truncation target selections")):
        value = summary[key]
        removed_key = "lost_from_first_screen" if key == "accepted_prefix_target" else "removed_from_first_screen"
        lines.append(
            f"  {label}: {value['rows']:,} rows / {value['selections']:,} selections; "
            f"first-screen corrections baseline={value['visible_baseline']:,}, "
            f"penalized={value['visible_penalized']:,}, "
            f"moved out={value[removed_key]:,}")
    return lines


def first_text_index(menu: list[tuple[str, str]], text: str) -> int | None:
    for index, (candidate, _) in enumerate(menu):
        if candidate == text:
            return index
    return None


def chosen_location_kind(block: dict, chosen: str) -> str:
    in_correction = any(text == chosen and is_correction(comment)
                        for text, comment in block["menu"])
    in_original = any(text == chosen and not is_correction(comment)
                      for text, comment in block["menu"])
    if in_correction and in_original:
        return "both"
    if in_correction:
        return "correction_only"
    if in_original:
        return "original_only"
    return "absent"


def model_loaded(metadata: dict) -> bool:
    return any(line != "MODEL_MAP\t(none)" for line in metadata["model_lines"])


def _acc(counter: dict, key: str, weight: int) -> None:
    value = counter.setdefault(key, [0, 0])
    value[0] += 1
    value[1] += weight


def alignment_summary(rows: list[dict], blocks: dict[str, dict]) -> dict:
    matrix = {key: [0, 0] for key in MATRIX_ORDER}
    top_text = {"equal": [0, 0], "different": [0, 0]}
    top_pinyin = {"equal": [0, 0], "different": [0, 0]}
    original_top = {"equal": [0, 0], "different": [0, 0]}
    first_positions = {key: [0, 0] for key in POSITION_FIRST_ORDER}
    positions_by_outcome = {
        outcome: {key: [0, 0] for key in POSITION_BUCKETS}
        for outcome in report.OUTCOMES
    }
    chosen_location = {
        outcome: {key: [0, 0] for key in LOCATION_ORDER}
        for outcome in report.OUTCOMES
    }
    chosen_index = {"compared": [0, 0], "equal": [0, 0]}
    enter_excluded = [0, 0]
    for row in rows:
        block = blocks[row["rawPinyin"]]
        weight = row["count"]
        observed = row["correctionOffered"]
        replayed = replay_offered(block)
        key = ("both_true" if observed and replayed else
               "observed_only" if observed else
               "replay_only" if replayed else "both_false")
        _acc(matrix, key, weight)
        usage = block["usage0"]
        top_text_replay = usage[6] if len(usage) == 8 else ""
        top_pinyin_replay = usage[5] if len(usage) == 8 else ""
        original_top_replay = usage[7] if len(usage) == 8 else ""
        if observed and replayed:
            _acc(top_text, "equal" if top_text_replay == row["topCorrectionText"] else "different", weight)
            _acc(top_pinyin, "equal" if top_pinyin_replay == row["topCorrectionPinyin"] else "different",
                 weight)
        _acc(original_top,
             "equal" if original_top_replay == row["originalTopText"] else "different", weight)
        position = first_correction_position(block)
        bucket = ("none" if position is None else
                  "0" if position == 0 else
                  "1-2" if position <= 2 else
                  "3-9" if position <= 9 else "10+")
        _acc(first_positions, bucket, weight)
        if position is not None:
            _acc(positions_by_outcome[row["correctionOutcome"]], bucket, weight)
        if row["selectionMethod"] == "enter":
            enter_excluded[0] += 1
            enter_excluded[1] += weight
            continue
        _acc(chosen_location[row["correctionOutcome"]],
             chosen_location_kind(block, row["chosenText"]), weight)
        replay_index = first_text_index(block["menu"], row["chosenText"])
        if replay_index is not None:
            _acc(chosen_index, "compared", weight)
            if replay_index == row["candidateIndex"]:
                _acc(chosen_index, "equal", weight)
    return {
        "offered_matrix": matrix,
        "top_correction_text": top_text,
        "top_correction_pinyin": top_pinyin,
        "original_top": original_top,
        "first_positions": first_positions,
        "first_positions_by_outcome": positions_by_outcome,
        "chosen_location": chosen_location,
        "chosen_index": chosen_index,
        "enter_excluded": enter_excluded,
    }


def latency_summary(blocks: dict[str, dict]) -> dict:
    values = [block["action_ms"] for block in blocks.values()]
    return {
        "count": len(values),
        "mean": statistics.fmean(values) if values else 0.0,
        "p50": statistics.median(values) if values else 0.0,
        "max": max(values) if values else 0.0,
        "over24ms": sum(value > 24.0 for value in values),
    }


def _table(headers: list[str], body: list[list[str]]) -> list[str]:
    widths = [len(header) for header in headers]
    for line in body:
        for i, cell in enumerate(line):
            widths[i] = max(widths[i], len(cell))
    def fmt(cells):
        return "  ".join(cell.ljust(widths[i]) for i, cell in enumerate(cells)).rstrip()
    return [fmt(headers), fmt(["-" * width for width in widths])] + [fmt(line) for line in body]


def _share(value: int, total: int) -> str:
    return f"{value / total:.1%}" if total else "n/a"


def _rows_sel(value: list[int], total_rows: int, total_sel: int) -> str:
    return (f"{value[0]:,}/{total_rows:,} rows, {value[1]:,}/{total_sel:,} sel "
            f"({_share(value[1], total_sel)})")


def render_alignment(label: str, metadata: dict, blocks: dict[str, dict], summary: dict,
                     marker_model: bool) -> list[str]:
    total_rows = sum(value[0] for value in summary["offered_matrix"].values())
    total_sel = sum(value[1] for value in summary["offered_matrix"].values())
    lines = [
        f"Replay alignment: profile={label}",
        f"  protocol: {REPLAY_PROTOCOL}; blocks: {len(blocks)}; "
        f"process model loaded: {'yes' if model_loaded(metadata) else 'no'}; "
        f"marker model: {'yes' if marker_model else 'no'}",
    ]
    latency = latency_summary(blocks)
    if latency["count"]:
        lines.append(
            f"  action(19) latency ms: mean={latency['mean']:.2f} p50={latency['p50']:.2f} "
            f"max={latency['max']:.2f} over24ms={latency['over24ms']}/{latency['count']}")
    matrix = summary["offered_matrix"]
    parts = [f"{key}={_rows_sel(matrix[key], total_rows, total_sel)}" for key in MATRIX_ORDER]
    lines.append("  offered agreement: " + "; ".join(parts))
    for key, label_text in (("top_correction_text", "top correction text =="),
                            ("top_correction_pinyin", "top correction pinyin ==")):
        counts = summary[key]
        denominator_rows = counts["equal"][0] + counts["different"][0]
        denominator_sel = counts["equal"][1] + counts["different"][1]
        lines.append(f"  {label_text} observed: "
                     f"{counts['equal'][0]:,}/{denominator_rows:,} rows, "
                     f"{counts['equal'][1]:,}/{denominator_sel:,} sel "
                     f"({_share(counts['equal'][1], denominator_sel)})")
    original = summary["original_top"]
    lines.append(f"  originalTopText == observed: {original['equal'][0]:,}/{total_rows:,} rows, "
                 f"{original['equal'][1]:,}/{total_sel:,} sel "
                 f"({_share(original['equal'][1], total_sel)})")
    lines.append("  replay first-correction position (all observed rows):")
    body = [[bucket, str(summary["first_positions"][bucket][0]),
             f"{summary['first_positions'][bucket][1]:,}"]
            for bucket in POSITION_FIRST_ORDER]
    lines += ["    " + item for item in _table(["position", "rows", "selections"], body)]
    lines.append("  first-correction position by observed outcome (weighted selections; "
                 "rows without a replay correction omitted):")
    body = []
    for outcome in report.OUTCOMES:
        row = summary["first_positions_by_outcome"][outcome]
        if not any(row[bucket][0] for bucket in POSITION_BUCKETS):
            continue
        body.append([outcome] + [f"{row[bucket][1]:,}" for bucket in POSITION_BUCKETS])
    if body:
        lines += ["    " + item for item in _table(["outcome"] + list(POSITION_BUCKETS), body)]
    lines.append("  chosen text in replay menu (non-Enter observations; weighted selections):")
    body = []
    for outcome in report.OUTCOMES:
        row = summary["chosen_location"][outcome]
        if not any(row[key][0] for key in LOCATION_ORDER):
            continue
        body.append([outcome] + [f"{row[key][1]:,}" for key in LOCATION_ORDER])
    if body:
        lines += ["    " + item for item in _table(["outcome"] + list(LOCATION_ORDER), body)]
    excluded = summary["enter_excluded"]
    lines.append(f"    Enter observations excluded: {excluded[0]:,} rows, {excluded[1]:,} sel")
    compared = summary["chosen_index"]["compared"]
    equal = summary["chosen_index"]["equal"]
    lines.append(f"  chosen candidateIndex == replay menu index: "
                 f"{equal[0]:,}/{compared[0]:,} rows, {equal[1]:,}/{compared[1]:,} sel "
                 f"({_share(equal[1], compared[1])})")
    return lines


def _detail_rows(rows: list[dict], blocks: dict[str, dict], limit: int | None) -> list[tuple[dict, dict]]:
    selected = sorted(rows, key=lambda row: (
        -row["count"], row["rawPinyin"], row["chosenText"], row["candidateIndex"],
        row["selectionMethod"], row["correctionOutcome"]))
    if limit:
        selected = selected[:limit]
    result = []
    for row in selected:
        block = blocks[row["rawPinyin"]]
        usage = block["usage0"]
        position = first_correction_position(block)
        replay_index = first_text_index(block["menu"], row["chosenText"])
        replay = {
            "offered": replay_offered(block),
            "firstCorrectionPosition": position,
            "chosenTextIndex": replay_index,
            "topCorrectionPinyin": usage[5] if len(usage) == 8 else "",
            "topCorrectionText": usage[6] if len(usage) == 8 else "",
            "originalTopText": usage[7] if len(usage) == 8 else "",
        }
        result.append((row, replay))
    return result


def render_details(label: str, rows: list[dict], blocks: dict[str, dict],
                   limit: int | None) -> list[str]:
    selected = _detail_rows(rows, blocks, limit)
    lines = [
        "",
        f"Local per-example details: profile={label} "
        f"(do not commit; showing {len(selected)} of {len(rows)} rows)",
    ]
    headers = [
        "count", "outcome", "raw", "chosen", "index", "method", "syntax", "offered",
        "corrected", "topCorrPinyin", "topCorrText", "originalTop", "replayOffered",
        "replayFirstPos", "replayChosenIndex", "replayTopPinyin", "replayTopText",
        "replayOrigTop",
    ]
    body = []
    for row, replay in selected:
        body.append([
            str(row["count"]), row["correctionOutcome"], row["rawPinyin"], row["chosenText"],
            str(row["candidateIndex"]), row["selectionMethod"], row["pinyinSyntax"],
            "1" if row["correctionOffered"] else "0", row["correctedPinyin"],
            row["topCorrectionPinyin"], row["topCorrectionText"], row["originalTopText"],
            "1" if replay["offered"] else "0",
            "-" if replay["firstCorrectionPosition"] is None
            else str(replay["firstCorrectionPosition"]),
            "-" if replay["chosenTextIndex"] is None else str(replay["chosenTextIndex"]),
            replay["topCorrectionPinyin"], replay["topCorrectionText"],
            replay["originalTopText"],
        ])
    lines += _table(headers, body)
    return lines


def detail_payload(rows: list[dict], blocks: dict[str, dict], limit: int | None) -> list[dict]:
    return [
        {"observed": dict(row), "replay": replay}
        for row, replay in _detail_rows(rows, blocks, limit)
    ]


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True,
                        help="lince-correction-usage-v2 JSON export (read-only)")
    parser.add_argument("--variants", type=Path, required=True,
                        help="fat JAR built from current PinyinCorrection.kt, PinyinCorrectionPrior.kt, Variants.kt")
    parser.add_argument("--prior", type=Path, help="optional production lince-correction-prior.bin for search")
    parser.add_argument("--java", default="java", help="Java executable (default: java)")
    parser.add_argument("--replay", type=Path, required=True,
                        help="compiled engine_replay binary from current Engine sources")
    parser.add_argument("--plugins", type=Path, default=DEFAULT_PLUGINS,
                        help=f"host librime plugin directory (default: {DEFAULT_PLUGINS})")
    parser.add_argument("--profile-off", type=Path, help="disposable profile without model")
    parser.add_argument("--profile-on", type=Path, help="disposable profile with model")
    parser.add_argument("--output", type=Path,
                        help="optional local JSON report; must be under ignored build/ or docs/testing/")
    parser.add_argument("--prefix-penalty-cost", action="append", default=[], type=float,
                        metavar="COST",
                        help="also replay with this added edit cost for variants that truncate raw spelling; repeatable")
    parser.add_argument("--details", nargs="?", const=0, default=None, type=int, metavar="N",
                        help="print local per-example rows (N=0 or omitted: all; N>0: N highest-count)")
    args = parser.parse_args(argv)
    if args.details is not None and args.details < 0:
        parser.error("--details N must be >= 0")
    if any(not math.isfinite(cost) or cost <= 0 or cost > 100 for cost in args.prefix_penalty_cost):
        parser.error("--prefix-penalty-cost must be finite and in (0, 100]")
    if len(set(args.prefix_penalty_cost)) != len(args.prefix_penalty_cost):
        parser.error("--prefix-penalty-cost values must be unique")
    profiles = [(label, path) for label, path in
                (("off", args.profile_off), ("on", args.profile_on)) if path is not None]
    if not profiles:
        parser.error("at least one of --profile-off or --profile-on is required")
    try:
        header, rows = report.load_export(args.source)
        raws = sorted({row["rawPinyin"] for row in rows})
        _require(args.variants.is_file(), f"variants JAR not found: {args.variants}")
        _require(args.replay.is_file(), f"replay binary not found: {args.replay}")
        _require(args.plugins.is_dir(), f"plugin directory not found: {args.plugins}")
        markers = {label: read_profile_marker(path) for label, path in profiles}
        output_path = None
        if args.output is not None:
            output_path = check_private_output(args.output)
            _require(not output_path.exists(),
                     f"refusing to overwrite existing output: {args.output}")
        source_sha256 = hashlib.sha256(args.source.read_bytes()).hexdigest()
        variants = run_production_search(args.java, args.variants, args.prior, raws)
        replay_input = variants_to_replay_input(raws, variants)
        replays = {}
        penalty_replays: dict[str, dict[float, tuple[dict[str, dict], dict]]] = {}
        for label, path in profiles:
            replays[label] = run_replay(args.replay, path, args.plugins, replay_input, raws)
            penalty_replays[label] = {}
            for cost in args.prefix_penalty_cost:
                penalty_input = variants_to_replay_input(raws, variants, cost)
                penalty_replays[label][cost] = run_replay(
                    args.replay, path, args.plugins, penalty_input, raws)
    except (report.ReportError, ReplayError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    variant_total = sum(len(entry["variants"]) for entry in variants.values())
    variant_max = max((len(entry["variants"]) for entry in variants.values()), default=0)
    lines = [
        "Correction usage replay (read-only aggregate; host librime, not device evidence)",
        f"source: format={header['format']} app={header['exportAppVersion']} sha256={source_sha256}",
        f"rows: {len(rows):,} ({len(raws):,} unique raw spellings); "
        f"selections: {sum(row['count'] for row in rows):,}",
        f"production variants: {variant_total:,} total, max {variant_max:,} per raw; "
        f"protocol: {REPLAY_PROTOCOL}",
    ]
    summaries = {}
    for label, _ in profiles:
        blocks, metadata = replays[label]
        summary = alignment_summary(rows, blocks)
        summaries[label] = summary
        lines.append("")
        lines += render_alignment(label, metadata, blocks, summary,
                                  bool(markers[label].get("model")))
        for cost, (penalty_blocks, _) in penalty_replays[label].items():
            lines += render_prefix_penalty(
                cost, prefix_penalty_summary(rows, blocks, penalty_blocks))
    if args.details is not None:
        limit = None if args.details == 0 else args.details
        for label, _ in profiles:
            blocks, _ = replays[label]
            lines += render_details(label, rows, blocks, limit)
    if output_path is not None:
        payload = {
            "format": "lince-correction-usage-replay-report-v1",
            "source": {
                "sha256": source_sha256,
                "export_format": header["format"],
                "export_app_version": header["exportAppVersion"],
                "rows": len(rows),
                "selections": sum(row["count"] for row in rows),
                "unique_raw_spellings": len(raws),
            },
            "protocol": REPLAY_PROTOCOL,
            "variants": {"total": variant_total, "max_per_raw": variant_max},
            "profiles": {},
            "prefix_penalty_experiments": {},
        }
        for label, _ in profiles:
            blocks, metadata = replays[label]
            payload["profiles"][label] = {
                "model_loaded": model_loaded(metadata),
                "marker_model": bool(markers[label].get("model")),
                "blocks": len(blocks),
                "latency_ms": latency_summary(blocks),
                "alignment": summaries[label],
            }
            payload["prefix_penalty_experiments"][label] = {
                format(cost, ".8g"): prefix_penalty_summary(
                    rows, replays[label][0], penalty_blocks)
                for cost, (penalty_blocks, _) in penalty_replays[label].items()
            }
        if args.details is not None:
            limit = None if args.details == 0 else args.details
            payload["details"] = {
                label: detail_payload(rows, replays[label][0], limit) for label, _ in profiles
            }
        write_private_output(output_path, payload)
        lines.append(f"saved local report: {output_path}")
    sys.stdout.write("\n".join(lines) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
