#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Read-only diagnostics for lince-correction-usage-v2/v3 JSON exports.

The default output is aggregate only. Private text from individual selections
appears only with --details; keep that output local and out of tracked files.
"""
from __future__ import annotations

import argparse
import collections
import json
import re
import sys
from pathlib import Path

FORMAT = "lince-correction-usage-v3"
LEGACY_FORMAT = "lince-correction-usage-v2"
OUTCOMES = (
    "accepted_correction",
    "kept_original_over_correction",
    "raw_enter_over_correction",
    "raw_enter",
    "no_correction_offered",
)
SYNTAXES = ("segmentable", "not_segmentable", "unknown_double_pinyin")
SCRIPTS = ("cjk", "ascii", "mixed", "other")
METHODS = ("candidate", "space", "number_key", "enter")
SCHEMAS = ("lince", "double_pinyin", "double_pinyin_flypy")
SCOPES = ("whole", "partial")
SAMPLE_KEYS = frozenset({
    "schema", "rawPinyin", "chosenText", "correctedPinyin", "candidateIndex",
    "selectionMethod", "pinyinSyntax", "autoCorrectionEnabled", "correctionOffered",
    "correctionOutcome", "topCorrectionPinyin", "topCorrectionText", "originalTopText",
    "commitScope", "chosenScript", "exactRawMatch", "firstCorrectionPosition", "count",
})
LEGACY_SAMPLE_KEYS = SAMPLE_KEYS - {"firstCorrectionPosition"}
HEADER_KEYS = (
    "format", "exportAppVersion", "scope", "rowLimit", "droppedThisProcess",
    "totalSelections", "correctionSelections", "evictedSelections", "samples",
)
SPELLING = re.compile(r"[a-z';]+")
RAW_SPELLING = re.compile(r"[a-z';]{1,64}")
LENGTH_BUCKETS = ("1-2", "3-4", "5-8", "9-16", "17-24", ">24")
POSITION_BUCKETS = ("0", "1-2", "3+", "enter(-1)")
RELATION_ORDER = ("prefix_truncation", "edit", "extends_raw", "equal")
CATEGORY_ORDER = (
    "accepted_same_as_original_top",
    "accepted_text_change",
    "kept_original_top_at_index_0",
    "kept_original_top_displaced",
    "kept_other_original_candidate",
    "raw_enter_over_correction_exact",
    "raw_enter_over_correction_other",
    "raw_enter_exact",
    "raw_enter_other",
    "no_correction_offered_below_min_length",
    "no_correction_offered_with_searchable_length",
)


class ReportError(ValueError):
    """Invalid or unsupported usage export."""


def _require(condition: bool, message: str) -> None:
    if not condition:
        raise ReportError(message)


def _is_int(value) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def correction_outcome(method: str, offered: bool, corrected: str) -> str:
    if offered and method == "enter":
        return "raw_enter_over_correction"
    if offered and corrected:
        return "accepted_correction"
    if offered:
        return "kept_original_over_correction"
    if method == "enter":
        return "raw_enter"
    return "no_correction_offered"


def text_script(value: str) -> str:
    if not value:
        return "other"
    ascii_seen = cjk_seen = other_seen = False
    for char in value:
        code = ord(char)
        if code <= 0x7F:
            ascii_seen = True
        elif (
            0x3400 <= code <= 0x4DBF
            or 0x4E00 <= code <= 0x9FFF
            or 0xF900 <= code <= 0xFAFF
            or 0x20000 <= code <= 0x2FA1F
            or 0x30000 <= code <= 0x3347F
        ):
            cjk_seen = True
        else:
            other_seen = True
    if ascii_seen and cjk_seen and not other_seen:
        return "mixed"
    if ascii_seen and not cjk_seen and not other_seen:
        return "ascii"
    if cjk_seen and not ascii_seen and not other_seen:
        return "cjk"
    return "other"


def raw_relation(raw: str, other: str) -> str:
    if not other:
        return "none"
    if raw == other:
        return "equal"
    if raw.startswith(other):
        return "prefix_truncation"
    if other.startswith(raw):
        return "extends_raw"
    return "edit"


def length_bucket(length: int) -> str:
    if length <= 2:
        return "1-2"
    if length <= 4:
        return "3-4"
    if length <= 8:
        return "5-8"
    if length <= 16:
        return "9-16"
    if length <= 24:
        return "17-24"
    return ">24"


def position_bucket(index: int) -> str:
    if index < 0:
        return "enter(-1)"
    if index == 0:
        return "0"
    if index <= 2:
        return "1-2"
    return "3+"


def minimum_search_length(schema: str) -> int:
    return 3 if schema == "lince" else 2


def observed_category(row: dict) -> str:
    outcome = row["correctionOutcome"]
    if outcome == "accepted_correction":
        return (
            "accepted_same_as_original_top"
            if row["chosenText"] == row["originalTopText"]
            else "accepted_text_change"
        )
    if outcome == "kept_original_over_correction":
        if row["chosenText"] == row["originalTopText"]:
            return (
                "kept_original_top_at_index_0"
                if row["candidateIndex"] == 0
                else "kept_original_top_displaced"
            )
        return "kept_other_original_candidate"
    if outcome == "raw_enter_over_correction":
        return (
            "raw_enter_over_correction_exact"
            if row["exactRawMatch"]
            else "raw_enter_over_correction_other"
        )
    if outcome == "raw_enter":
        return "raw_enter_exact" if row["exactRawMatch"] else "raw_enter_other"
    below = len(row["rawPinyin"]) < minimum_search_length(row["schema"])
    return (
        "no_correction_offered_below_min_length"
        if below
        else "no_correction_offered_with_searchable_length"
    )


def _check_string(row: dict, name: str, index: int, *, allow_empty: bool) -> str:
    value = row[name]
    _require(isinstance(value, str), f"samples[{index}].{name}: expected string")
    if not allow_empty:
        _require(value != "", f"samples[{index}].{name}: must not be empty")
    _require(len(value) <= 512 or name == "rawPinyin", f"samples[{index}].{name}: too long")
    return value


def _check_spelling(row: dict, name: str, index: int, *, allow_empty: bool) -> str:
    value = _check_string(row, name, index, allow_empty=allow_empty)
    if value:
        _require(
            len(value) <= 64 and SPELLING.fullmatch(value) is not None,
            f"samples[{index}].{name}: expected lowercase pinyin spelling",
        )
    return value


def validate_export(document) -> tuple[dict, list[dict]]:
    _require(isinstance(document, dict), "export root: expected object")
    for key in HEADER_KEYS:
        _require(key in document, f"export: missing {key}")
    fmt = document["format"]
    _require(fmt in (LEGACY_FORMAT, FORMAT),
             f"export.format: unsupported format {fmt!r}; expected {LEGACY_FORMAT} or {FORMAT}")
    _require(isinstance(document["exportAppVersion"], str) and document["exportAppVersion"],
             "export.exportAppVersion: expected non-empty string")
    _require(isinstance(document["scope"], str) and document["scope"],
             "export.scope: expected non-empty string")
    for key in ("rowLimit", "droppedThisProcess", "totalSelections",
                "correctionSelections", "evictedSelections"):
        _require(_is_int(document[key]) and document[key] >= 0,
                 f"export.{key}: expected non-negative integer")
    _require(document["rowLimit"] > 0, "export.rowLimit: expected positive integer")
    samples = document["samples"]
    _require(isinstance(samples, list), "export.samples: expected array")
    _require(len(samples) <= document["rowLimit"],
             "export.samples: exceeds rowLimit")
    rows = []
    seen_keys = set()
    total = accepted = 0
    unique_raw = set()
    for index, raw_row in enumerate(samples):
        _require(isinstance(raw_row, dict), f"samples[{index}]: expected object")
        expected_sample_keys = LEGACY_SAMPLE_KEYS if fmt == LEGACY_FORMAT else SAMPLE_KEYS
        missing = expected_sample_keys - raw_row.keys()
        extra = raw_row.keys() - expected_sample_keys
        _require(not missing, f"samples[{index}]: missing fields {sorted(missing)}")
        _require(not extra, f"samples[{index}]: unexpected fields {sorted(extra)}")
        row = dict(raw_row)
        if fmt == LEGACY_FORMAT:
            row["firstCorrectionPosition"] = None
        raw = _check_string(row, "rawPinyin", index, allow_empty=False)
        _require(RAW_SPELLING.fullmatch(raw) is not None,
                 f"samples[{index}].rawPinyin: expected lowercase a-z/'/; spelling")
        _require(row["schema"] in SCHEMAS, f"samples[{index}].schema: unexpected enum")
        _require(row["pinyinSyntax"] in SYNTAXES,
                 f"samples[{index}].pinyinSyntax: unexpected enum")
        _require(row["selectionMethod"] in METHODS,
                 f"samples[{index}].selectionMethod: unexpected enum")
        _require(row["commitScope"] in SCOPES,
                 f"samples[{index}].commitScope: unexpected enum")
        _require(row["chosenScript"] in SCRIPTS,
                 f"samples[{index}].chosenScript: unexpected enum")
        _require(row["correctionOutcome"] in OUTCOMES,
                 f"samples[{index}].correctionOutcome: unexpected enum")
        for name in ("autoCorrectionEnabled", "correctionOffered", "exactRawMatch"):
            _require(isinstance(row[name], bool), f"samples[{index}].{name}: expected boolean")
        _require(_is_int(row["count"]) and row["count"] > 0,
                 f"samples[{index}].count: expected positive integer")
        _require(_is_int(row["candidateIndex"]) and -1 <= row["candidateIndex"] <= 10000,
                 f"samples[{index}].candidateIndex: expected integer in -1..10000")
        position = row["firstCorrectionPosition"]
        _require(position is None or (_is_int(position) and 0 <= position < 256),
                 f"samples[{index}].firstCorrectionPosition: expected null or integer in 0..255")
        _require(position is None or row["correctionOffered"],
                 f"samples[{index}].firstCorrectionPosition: set without offered correction")
        chosen = _check_string(row, "chosenText", index, allow_empty=False)
        top_text = _check_string(row, "topCorrectionText", index, allow_empty=True)
        _check_string(row, "originalTopText", index, allow_empty=True)
        corrected = _check_spelling(row, "correctedPinyin", index, allow_empty=True)
        top_pinyin = _check_spelling(row, "topCorrectionPinyin", index, allow_empty=True)
        _require(row["correctionOutcome"] ==
                 correction_outcome(row["selectionMethod"], row["correctionOffered"], corrected),
                 f"samples[{index}].correctionOutcome: does not match method/offered/corrected")
        _require(row["chosenScript"] == text_script(chosen),
                 f"samples[{index}].chosenScript: does not match chosenText")
        _require(row["exactRawMatch"] == (chosen.lower() == raw.lower()),
                 f"samples[{index}].exactRawMatch: does not match chosenText/rawPinyin")
        _require(row["correctionOffered"] == bool(top_pinyin) == bool(top_text),
                 f"samples[{index}]: correctionOffered must match top correction fields")
        if not row["correctionOffered"]:
            _require(not corrected, f"samples[{index}].correctedPinyin: set without offered correction")
        if row["selectionMethod"] == "enter":
            _require(row["candidateIndex"] == -1,
                     f"samples[{index}].candidateIndex: Enter observation must be -1")
            _require(chosen == raw, f"samples[{index}].chosenText: Enter observation must keep raw input")
            _require(not corrected,
                     f"samples[{index}].correctedPinyin: Enter observation cannot choose a correction")
        else:
            _require(row["candidateIndex"] >= 0,
                     f"samples[{index}].candidateIndex: non-Enter selection must be non-negative")
        key = tuple(row[name] for name in SAMPLE_KEYS if name != "count")
        _require(key not in seen_keys, f"samples[{index}]: duplicate grouping key")
        seen_keys.add(key)
        rows.append(row)
        total += row["count"]
        accepted += row["count"] if corrected else 0
        unique_raw.add(raw)
    _require(total == document["totalSelections"],
             f"export.totalSelections: header {document['totalSelections']} != rows {total}")
    _require(accepted == document["correctionSelections"],
             f"export.correctionSelections: header {document['correctionSelections']} != rows {accepted}")
    return document, rows


def load_export(path: Path) -> tuple[dict, list[dict]]:
    try:
        text = path.read_text(encoding="utf-8")
    except OSError as error:
        raise ReportError(f"cannot read export: {error}") from error
    except UnicodeDecodeError as error:
        raise ReportError("export is not valid UTF-8") from error
    try:
        document = json.loads(text)
    except json.JSONDecodeError as error:
        raise ReportError(f"export is not valid JSON: {error.msg}") from error
    return validate_export(document)


def _share(value: int, total: int) -> str:
    return f"{value / total:.1%}" if total else "n/a"


def _rows_sel(selected: list[dict]) -> tuple[int, int]:
    return len(selected), sum(row["count"] for row in selected)


def _weight(rows: list[dict], predicate) -> tuple[int, int]:
    return _rows_sel([row for row in rows if predicate(row)])


def _table(headers: list[str], body: list[list[str]]) -> list[str]:
    widths = [len(header) for header in headers]
    for line in body:
        for i, cell in enumerate(line):
            widths[i] = max(widths[i], len(cell))
    def fmt(cells):
        return "  ".join(cell.ljust(widths[i]) for i, cell in enumerate(cells)).rstrip()
    return [fmt(headers), fmt(["-" * width for width in widths])] + [fmt(line) for line in body]


def _outcome_map(rows: list[dict]) -> dict[str, list[dict]]:
    return {outcome: [row for row in rows if row["correctionOutcome"] == outcome]
            for outcome in OUTCOMES}


def _outcome_table(rows: list[dict], groups: list[dict], total: int) -> list[str]:
    body = []
    for group in groups:
        cells = [str(len(group)), f"{sum(r['count'] for r in group):,}"]
        cells += [f"{sum(r['count'] for r in group if r['correctionOutcome'] == outcome):,}"
                  for outcome in OUTCOMES]
        body.append(cells)
    return body


def _layer_table(title: str, rows: list[dict], key_fn, order: list[str]) -> list[str]:
    total = sum(row["count"] for row in rows)
    grouped = {key: [row for row in rows if key_fn(row) == key] for key in order}
    headers = ["layer", "rows", "selections", "offered_sel"] + list(OUTCOMES)
    body = []
    for key in order:
        group = grouped[key]
        if not group:
            continue
        cells = [key, str(len(group)), f"{sum(r['count'] for r in group):,}",
                 f"{sum(r['count'] for r in group if r['correctionOffered']):,}"]
        cells += [f"{sum(r['count'] for r in group if r['correctionOutcome'] == outcome):,}"
                  for outcome in OUTCOMES]
        body.append(cells)
    lines = [f"{title} (weighted selections unless noted; total {total:,})"]
    if body:
        lines += _table(headers, body)
    return lines


def render_summary(header: dict, rows: list[dict], *, filter_note: str | None = None) -> str:
    total_selections = sum(row["count"] for row in rows)
    unique_raw = len({row["rawPinyin"] for row in rows})
    offered = [row for row in rows if row["correctionOffered"]]
    not_offered = [row for row in rows if not row["correctionOffered"]]
    offered_sel = sum(row["count"] for row in offered)
    not_offered_sel = sum(row["count"] for row in not_offered)
    offered_share = f"{offered_sel / total_selections:.1%}" if total_selections else "n/a"
    not_offered_share = f"{not_offered_sel / total_selections:.1%}" if total_selections else "n/a"
    outcome_groups = _outcome_map(rows)
    lines = [
        "Correction usage diagnostic (read-only aggregate)",
        f"format: {header['format']}",
        f"app: {header['exportAppVersion']}",
        f"scope: {header['scope']}",
        f"rows: {len(rows):,} ({unique_raw:,} unique raw spellings)",
        f"selections: {total_selections:,} (sum of row counts)",
        f"source counters (full export): rows={len(header['samples'])} "
        f"totalSelections={header['totalSelections']} correctionSelections={header['correctionSelections']} "
        f"rowLimit={header['rowLimit']} droppedThisProcess={header['droppedThisProcess']} "
        f"evictedSelections={header['evictedSelections']}",
    ]
    if filter_note:
        lines.append(f"filter: {filter_note}")
    lines += [
        "validation: passed (modes, field types/enums, derived fields, dedup key, counters)",
        "",
        "Outcomes (rows, weighted selections, share of selections)",
    ]
    outcome_body = []
    for outcome in OUTCOMES:
        group = outcome_groups[outcome]
        selections = sum(row["count"] for row in group)
        outcome_body.append([outcome, str(len(group)), f"{selections:,}",
                             f"{selections / total_selections:.1%}" if total_selections else "n/a"])
    lines += _table(["outcome", "rows", "selections", "share"], outcome_body)
    lines += [
        "",
        "Offered menu",
        f"offered=True: {len(offered):,} rows / {offered_sel:,} selections ({offered_share} of selections)",
        f"  accepted={sum(r['count'] for r in offered if r['correctionOutcome'] == 'accepted_correction'):,} "
        f"kept={sum(r['count'] for r in offered if r['correctionOutcome'] == 'kept_original_over_correction'):,} "
        f"raw_enter_over_correction="
        f"{sum(r['count'] for r in offered if r['correctionOutcome'] == 'raw_enter_over_correction'):,}",
        f"  acceptance share of offered selections: "
        f"{sum(r['count'] for r in offered if r['correctionOutcome'] == 'accepted_correction'):,}/"
        f"{offered_sel:,} ({_share(sum(r['count'] for r in offered if r['correctionOutcome'] == 'accepted_correction'), offered_sel)})",
        f"  kept share of offered selections: "
        f"{sum(r['count'] for r in offered if r['correctionOutcome'] == 'kept_original_over_correction'):,}/"
        f"{offered_sel:,} ({_share(sum(r['count'] for r in offered if r['correctionOutcome'] == 'kept_original_over_correction'), offered_sel)})",
        f"  raw-enter-over-correction share of offered selections: "
        f"{sum(r['count'] for r in offered if r['correctionOutcome'] == 'raw_enter_over_correction'):,}/"
        f"{offered_sel:,} ({_share(sum(r['count'] for r in offered if r['correctionOutcome'] == 'raw_enter_over_correction'), offered_sel)})",
        f"offered=False: {len(not_offered):,} rows / {not_offered_sel:,} selections ({not_offered_share} of selections)",
        f"  raw_enter={sum(r['count'] for r in not_offered if r['correctionOutcome'] == 'raw_enter'):,} "
        f"no_correction_offered="
        f"{sum(r['count'] for r in not_offered if r['correctionOutcome'] == 'no_correction_offered'):,}",
        "",
    ]
    category_groups = collections.defaultdict(list)
    for row in rows:
        category_groups[observed_category(row)].append(row)
    lines.append("Observed category split (not user intent; rows / weighted selections)")
    category_body = []
    for category in CATEGORY_ORDER:
        group = category_groups.get(category, [])
        category_body.append([category, str(len(group)), f"{sum(r['count'] for r in group):,}"])
    lines += _table(["category", "rows", "selections"], category_body)
    lines.append("")

    lines += _layer_table("Length buckets", rows, lambda row: length_bucket(len(row["rawPinyin"])),
                          list(LENGTH_BUCKETS))
    lines.append("")
    lines += _layer_table("Pinyin syntax", rows, lambda row: row["pinyinSyntax"], list(SYNTAXES))
    lines.append("")
    lines += _layer_table("Chosen script", rows, lambda row: row["chosenScript"], list(SCRIPTS))
    lines.append("")

    offered_relation = collections.defaultdict(list)
    for row in offered:
        offered_relation[raw_relation(row["rawPinyin"], row["topCorrectionPinyin"])].append(row)
    body = []
    for relation in RELATION_ORDER:
        group = offered_relation.get(relation, [])
        body.append([
            relation, str(len(group)), f"{sum(r['count'] for r in group):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'accepted_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'kept_original_over_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'raw_enter_over_correction'):,}",
        ])
    lines.append(f"Top correction spelling vs raw (offered rows only; selections total {offered_sel:,})")
    lines += _table(["relation", "rows", "selections", "accepted", "kept", "reo"], body)
    accepted_rows = outcome_groups["accepted_correction"]
    accepted_relation = collections.defaultdict(list)
    for row in accepted_rows:
        accepted_relation[raw_relation(row["rawPinyin"], row["correctedPinyin"])].append(row)
    lines += ["", "Selected correction spelling vs raw (accepted rows only)"]
    body = []
    for relation in RELATION_ORDER:
        group = accepted_relation.get(relation, [])
        body.append([relation, str(len(group)), f"{sum(r['count'] for r in group):,}"])
    lines += _table(["relation", "rows", "selections"], body)
    lines.append("")

    position_groups = collections.defaultdict(list)
    for row in rows:
        position_groups[position_bucket(row["candidateIndex"])].append(row)
    lines.append("Candidate position (weighted selections)")
    body = []
    for bucket in POSITION_BUCKETS:
        group = position_groups.get(bucket, [])
        body.append([
            bucket, str(len(group)), f"{sum(r['count'] for r in group):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'accepted_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'kept_original_over_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'raw_enter_over_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'raw_enter'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'no_correction_offered'):,}",
        ])
    lines += _table(["position", "rows", "selections", "accepted", "kept", "reo", "raw_enter", "no_offered"], body)
    lines.append("")

    first_screen_order = ("0", "1-2", "3-5", "6-9", "10+", "not_in_first_screen", "no_correction")
    first_screen = collections.defaultdict(list)
    for row in rows:
        position = row["firstCorrectionPosition"]
        bucket = (
            "no_correction" if not row["correctionOffered"] else
            "not_in_first_screen" if position is None else
            "0" if position == 0 else
            "1-2" if position <= 2 else
            "3-5" if position <= 5 else
            "6-9" if position <= 9 else "10+"
        )
        first_screen[bucket].append(row)
    lines.append("First correction position on page zero (null v2 rows are not retrospectively known)")
    body = []
    for bucket in first_screen_order:
        group = first_screen[bucket]
        if not group:
            continue
        body.append([
            bucket, str(len(group)), f"{sum(r['count'] for r in group):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'accepted_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'kept_original_over_correction'):,}",
            f"{sum(r['count'] for r in group if r['correctionOutcome'] == 'raw_enter_over_correction'):,}",
        ])
    lines += _table(["position", "rows", "selections", "accepted", "kept", "raw_enter_over"], body)
    lines.append("")

    lines.append("Diagnostic checks (rows / weighted selections)")
    checks = []
    def add_check(label: str, predicate) -> None:
        count_rows, count_sel = _weight(rows, predicate)
        checks.append([label, str(count_rows), f"{count_sel:,}", _share(count_sel, total_selections)])

    add_check("offered and topCorrectionText == originalTopText",
              lambda r: r["correctionOffered"] and r["topCorrectionText"] == r["originalTopText"])
    add_check("accepted and chosenText == originalTopText",
              lambda r: r["correctionOutcome"] == "accepted_correction"
              and r["chosenText"] == r["originalTopText"])
    add_check("accepted and chosenText == topCorrectionText",
              lambda r: r["correctionOutcome"] == "accepted_correction"
              and r["chosenText"] == r["topCorrectionText"])
    add_check("accepted and correctedPinyin == topCorrectionPinyin",
              lambda r: r["correctionOutcome"] == "accepted_correction"
              and r["correctedPinyin"] == r["topCorrectionPinyin"])
    add_check("kept and chosenText == originalTopText and index == 0",
              lambda r: r["correctionOutcome"] == "kept_original_over_correction"
              and r["chosenText"] == r["originalTopText"] and r["candidateIndex"] == 0)
    add_check("kept and chosenText == originalTopText and index > 0",
              lambda r: r["correctionOutcome"] == "kept_original_over_correction"
              and r["chosenText"] == r["originalTopText"] and r["candidateIndex"] > 0)
    add_check("kept and chosenText != originalTopText",
              lambda r: r["correctionOutcome"] == "kept_original_over_correction"
              and r["chosenText"] != r["originalTopText"])
    add_check("prefix-truncation top correction",
              lambda r: r["correctionOffered"]
              and raw_relation(r["rawPinyin"], r["topCorrectionPinyin"]) == "prefix_truncation")
    add_check("  ...accepted", lambda r: r["correctionOffered"]
              and raw_relation(r["rawPinyin"], r["topCorrectionPinyin"]) == "prefix_truncation"
              and r["correctionOutcome"] == "accepted_correction")
    add_check("  ...kept", lambda r: r["correctionOffered"]
              and raw_relation(r["rawPinyin"], r["topCorrectionPinyin"]) == "prefix_truncation"
              and r["correctionOutcome"] == "kept_original_over_correction")
    add_check("  ...raw_enter_over_correction", lambda r: r["correctionOffered"]
              and raw_relation(r["rawPinyin"], r["topCorrectionPinyin"]) == "prefix_truncation"
              and r["correctionOutcome"] == "raw_enter_over_correction")
    add_check("raw_enter_over_correction with exactRawMatch",
              lambda r: r["correctionOutcome"] == "raw_enter_over_correction" and r["exactRawMatch"])
    add_check("raw_enter_over_correction with chosenScript == ascii",
              lambda r: r["correctionOutcome"] == "raw_enter_over_correction"
              and r["chosenScript"] == "ascii")
    add_check("raw_enter with exactRawMatch",
              lambda r: r["correctionOutcome"] == "raw_enter" and r["exactRawMatch"])
    add_check("no_correction_offered below schema minimum length",
              lambda r: r["correctionOutcome"] == "no_correction_offered"
              and len(r["rawPinyin"]) < minimum_search_length(r["schema"]))
    add_check("no_correction_offered at searchable length",
              lambda r: r["correctionOutcome"] == "no_correction_offered"
              and len(r["rawPinyin"]) >= minimum_search_length(r["schema"]))
    lines += _table(["check", "rows", "selections", "share"], checks)
    return "\n".join(lines) + "\n"


def sorted_details(rows: list[dict]) -> list[dict]:
    return sorted(rows, key=lambda row: (
        -row["count"], row["rawPinyin"], row["chosenText"], row["candidateIndex"],
        row["selectionMethod"], row["correctedPinyin"], row["topCorrectionPinyin"],
        row["topCorrectionText"], row["originalTopText"], row["schema"],
    ))


def render_details(rows: list[dict], limit: int | None = None) -> str:
    selected = sorted_details(rows)
    if limit:
        selected = selected[:limit]
    lines = [
        "",
        f"Local per-example details (do not commit; showing {len(selected)} of {len(rows)} rows)",
    ]
    headers = [
        "count", "outcome", "raw", "chosen", "index", "method", "syntax", "script",
        "offered", "auto", "exact", "corrected", "topCorrPinyin", "topCorrText",
        "originalTop", "firstCorrectionPosition", "scope",
    ]
    body = []
    for row in selected:
        body.append([
            str(row["count"]), row["correctionOutcome"], row["rawPinyin"], row["chosenText"],
            str(row["candidateIndex"]), row["selectionMethod"], row["pinyinSyntax"],
            row["chosenScript"], "1" if row["correctionOffered"] else "0",
            "1" if row["autoCorrectionEnabled"] else "0", "1" if row["exactRawMatch"] else "0",
            row["correctedPinyin"], row["topCorrectionPinyin"], row["topCorrectionText"],
            row["originalTopText"], "-" if row["firstCorrectionPosition"] is None
            else str(row["firstCorrectionPosition"]), row["commitScope"],
        ])
    lines += _table(headers, body)
    return "\n".join(lines) + "\n"


def run(source: Path, *, details: int | None = None, raw_filter: list[str] | None = None) -> str:
    header, all_rows = load_export(source)
    rows = all_rows
    filter_note = None
    if raw_filter:
        wanted = set(raw_filter)
        rows = [row for row in all_rows if row["rawPinyin"] in wanted]
        missing = sorted(wanted - {row["rawPinyin"] for row in rows})
        _require(not missing, f"--raw: {len(missing)} spelling(s) absent from export")
        filter_note = f"--raw selected {len(rows)} of {len(all_rows)} rows"
    text = render_summary(header, rows, filter_note=filter_note)
    if details is not None:
        text += render_details(rows, None if details == 0 else details)
    return text


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="lince-correction-usage-v2 JSON export (read-only)")
    parser.add_argument(
        "--details", nargs="?", const=0, default=None, type=int, metavar="N",
        help="append local per-example rows (N=0 or omitted: all; N>0: N highest-count rows)",
    )
    parser.add_argument(
        "--raw", action="append", default=[], metavar="SPELLING",
        help="restrict the report to a raw spelling; local drill-down, repeatable",
    )
    args = parser.parse_args(argv)
    if args.details is not None and args.details < 0:
        parser.error("--details N must be >= 0")
    try:
        sys.stdout.write(run(args.source, details=args.details, raw_filter=args.raw))
    except ReportError as error:
        print(f"error: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
