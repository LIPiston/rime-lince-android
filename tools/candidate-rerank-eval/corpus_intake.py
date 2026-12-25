#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Offline intake validator for independent Chinese acceptance corpora.

Validates a UTF-8 TSV manifest supplied by the user/maintainer (e.g., derived
from Common Voice, AISHELL-1, zhwiki, or an original licensed corpus) without
downloading data, reading real Rime menus, or claiming quality improvement.

Required TSV columns:
  sentence_id   text   source_group   license
Optional TSV columns:
  source_url    split

External `split` hints are audited for leakage/overlap but never trusted for
assignment: splits are always recomputed deterministically from `source_group`
using `sha256(source_group)[:8] % 100` (acceptance 0..19, development 20..99).
"""

import argparse
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import re
import unicodedata

REQUIRED_COLUMNS = ("sentence_id", "text", "source_group", "license")
SPLIT_RULE = "sha256(source_group)-first8-mod100: acceptance0..19/development20..99"
NORMALIZATION_RULE = "unicodedata-NFKC + strip + collapse-whitespace"
MIN_BOOTSTRAP_GROUPS = 30
MIN_HAN_CHARS = 2

HAN_RE = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\U00020000-\U000323af]")
WHITESPACE_RE = re.compile(r"\s+")


def normalize_text(text):
    return WHITESPACE_RE.sub(" ", unicodedata.normalize("NFKC", text).strip())


def has_chinese_content(text):
    return len(HAN_RE.findall(text)) >= MIN_HAN_CHARS


def canonical_external_split(value):
    lowered = value.strip().lower()
    if lowered in ("acceptance", "test", "heldout", "held-out", "val", "validation"):
        return "acceptance"
    if lowered in ("development", "dev", "train"):
        return "development"
    return lowered or None


def compute_split(source_group):
    digest = hashlib.sha256(source_group.encode("utf-8")).hexdigest()
    bucket = int(digest[:8], 16) % 100
    return "acceptance" if bucket < 20 else "development"


def validate_tsv(path, *, default_source_url=None, max_rejections_listed=200):
    raw = path.read_bytes()
    input_sha = hashlib.sha256(raw).hexdigest()
    try:
        decoded = raw.decode("utf-8")
    except UnicodeDecodeError as error:
        raise ValueError(f"input is not valid UTF-8: {error}") from error

    lines = decoded.splitlines()
    if not lines:
        raise ValueError("input TSV is empty")
    header = lines[0].split("\t")
    if len(set(header)) != len(header):
        raise ValueError("duplicate column name in TSV header")
    missing_cols = [col for col in REQUIRED_COLUMNS if col not in header]
    if missing_cols:
        raise ValueError(f"missing required TSV columns: {', '.join(missing_cols)}")

    col_index = {name: idx for idx, name in enumerate(header)}
    has_split_col = "split" in col_index
    has_url_col = "source_url" in col_index

    # First pass: inspect external split declarations (if present) for leakage.
    external_splits_by_group = defaultdict(set)
    external_splits_by_norm_text = defaultdict(set)
    parsed_rows = []
    for line_no, raw_line in enumerate(lines[1:], start=2):
        if not raw_line.strip():
            continue
        fields = raw_line.split("\t")
        if len(fields) != len(header):
            parsed_rows.append((line_no, None, "bad-column-count"))
            continue
        row = {name: fields[idx].strip() for name, idx in col_index.items()}
        parsed_rows.append((line_no, row, None))
        if has_split_col:
            ext_split = canonical_external_split(row["split"])
            if ext_split in ("acceptance", "development"):
                if row["source_group"]:
                    external_splits_by_group[row["source_group"]].add(ext_split)
                if row["text"]:
                    norm = normalize_text(row["text"])
                    if norm:
                        external_splits_by_norm_text[norm].add(ext_split)

    overlapping_groups = {
        group for group, splits in external_splits_by_group.items() if len(splits) > 1
    }
    leaked_texts = {
        norm for norm, splits in external_splits_by_norm_text.items() if len(splits) > 1
    }

    seen_ids = set()
    seen_norm_texts = set()
    reason_counts = Counter()
    rejections = []
    accepted = []
    declared_licenses = Counter()
    source_urls = set()
    if default_source_url:
        source_urls.add(default_source_url)
    split_groups = {"development": set(), "acceptance": set()}
    split_counts = Counter({"development": 0, "acceptance": 0})
    external_split_mismatches = 0

    def reject(line_no, sentence_id, reason):
        reason_counts[reason] += 1
        if len(rejections) < max_rejections_listed:
            rejections.append({
                "lineNumber": line_no,
                "sentenceId": sentence_id or None,
                "reason": reason,
            })

    for line_no, row, parse_error in parsed_rows:
        if parse_error:
            reject(line_no, None, parse_error)
            continue
        sid = row["sentence_id"]
        text = row["text"]
        group = row["source_group"]
        lic = row["license"]
        if not sid:
            reject(line_no, sid, "missing-sentence-id")
            continue
        if not text:
            reject(line_no, sid, "empty-text")
            continue
        if not group:
            reject(line_no, sid, "missing-source-group")
            continue
        if not lic:
            reject(line_no, sid, "missing-license")
            continue
        if not has_chinese_content(text):
            reject(line_no, sid, "non-chinese-text")
            continue
        norm = normalize_text(text)
        if sid in seen_ids:
            reject(line_no, sid, "duplicate-sentence-id")
            continue
        if norm in leaked_texts:
            reject(line_no, sid, "cross-split-sentence-leakage")
            continue
        if group in overlapping_groups:
            reject(line_no, sid, "source-group-cross-split-overlap")
            continue
        if norm in seen_norm_texts:
            reject(line_no, sid, "duplicate-normalized-sentence")
            continue

        assigned_split = compute_split(group)
        if has_split_col and row["split"]:
            ext_split = canonical_external_split(row["split"])
            if ext_split != assigned_split:
                external_split_mismatches += 1

        seen_ids.add(sid)
        seen_norm_texts.add(norm)
        declared_licenses[lic] += 1
        if has_url_col and row["source_url"]:
            source_urls.add(row["source_url"])
        split_counts[assigned_split] += 1
        split_groups[assigned_split].add(group)
        accepted.append({
            "sentence_id": sid,
            "source_group": group,
            "license": lic,
            "split": assigned_split,
        })

    acceptance_groups = len(split_groups["acceptance"])
    development_groups = len(split_groups["development"])
    min_group_floor_met = acceptance_groups >= MIN_BOOTSTRAP_GROUPS
    return {
        "kind": "independent-chinese-corpus-intake-manifest",
        "formatVersion": 1,
        "inputSha256": input_sha,
        "inputBytes": len(raw),
        "inputFormat": "utf-8-tsv",
        "normalizationRule": NORMALIZATION_RULE,
        "splitRule": SPLIT_RULE,
        "externalSplitTrusted": False,
        "sourceInfo": {
            "declaredLicenses": dict(sorted(declared_licenses.items())),
            "sourceUrls": sorted(source_urls),
            "maintainerApprovalRequired": True,
        },
        "counts": {
            "totalDataRows": len(parsed_rows),
            "acceptedRows": len(accepted),
            "rejectedRows": sum(reason_counts.values()),
            "duplicateSentenceCount": reason_counts["duplicate-normalized-sentence"],
            "duplicateSentenceIdCount": reason_counts["duplicate-sentence-id"],
            "crossSplitSentenceLeakageCount": reason_counts["cross-split-sentence-leakage"],
            "sourceGroupCrossSplitOverlapCount": reason_counts["source-group-cross-split-overlap"],
            "nonChineseCount": reason_counts["non-chinese-text"],
            "missingSourceGroupCount": reason_counts["missing-source-group"],
            "missingLicenseCount": reason_counts["missing-license"],
            "missingTextCount": reason_counts["empty-text"],
            "missingSentenceIdCount": reason_counts["missing-sentence-id"],
            "externalSplitMismatchCount": external_split_mismatches,
        },
        "rejectionReasonCounts": dict(sorted(reason_counts.items())),
        "rejectionsTruncated": sum(reason_counts.values()) > len(rejections),
        "rejections": rejections,
        "splits": {
            "development": {
                "sentences": split_counts["development"],
                "uniqueSourceGroups": development_groups,
            },
            "acceptance": {
                "sentences": split_counts["acceptance"],
                "uniqueSourceGroups": acceptance_groups,
            },
        },
        "gates": {
            "minBootstrapSourceGroups": MIN_BOOTSTRAP_GROUPS,
            "acceptanceSourceGroupsMet": min_group_floor_met,
            "realMenuCoverageVerified": False,
            "c1bDataSideMinFloorMet": False,
            "qualityEvaluated": False,
            "qualityPassed": False,
            "sufficientForQualityClaim": False,
            "note": (
                "30 independent groups is only the minimum bootstrap floor, NOT a sufficient "
                "sample size. C1-B acceptance additionally requires at least 30 observable "
                "context groups each with >=2 homophone candidates verified complete on the "
                "real Rime menu via isolated C1-A oracle audit."
            ),
        },
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, required=True, help="UTF-8 TSV corpus intake file")
    parser.add_argument("--source-url", help="Official dataset/license URL to record in manifest")
    parser.add_argument("--output", type=Path, required=True, help="New manifest JSON path (no overwrite)")
    args = parser.parse_args()
    try:
        manifest = validate_tsv(args.input, default_source_url=args.source_url)
        manifest["toolSha256"] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
        with args.output.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True) + "\n")
        print(json.dumps({
            "inputSha256": manifest["inputSha256"],
            "counts": manifest["counts"],
            "splits": manifest["splits"],
            "gates": manifest["gates"],
        }, ensure_ascii=False, sort_keys=True))
    except (OSError, ValueError) as error:
        parser.exit(1, f"corpus-intake: {error}\n")


if __name__ == "__main__":
    main()
