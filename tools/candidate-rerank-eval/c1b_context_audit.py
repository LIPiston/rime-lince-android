#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Audit a frozen C1-B natural-development request set offline.

Joins pre-fixed request snapshots with the public count source and frozen C1-A
coverage evidence. Missing evidence never becomes zero or a negative score;
there is no Android candidate consumer and no product order change.
"""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path

import context_scores as scores


def complete_coverage(case, row, snapshot, candidate):
    if case is None or case.get("status") != "ok":
        return False, "coverage-case-unavailable"
    if case.get("input") != snapshot.get("input"):
        return False, "coverage-input-mismatch"
    if case.get("schema") != snapshot["identity"]["schema"]:
        return False, "coverage-schema-mismatch"
    if row is None:
        return False, "coverage-row-missing"
    input_bytes = len(case["input"].encode("utf-8"))
    if (row.get("kind") == "complete" and row.get("oracleStatus") == "verified-complete" and
            row.get("probeStart") == 0 and row.get("probeEnd") == input_bytes and
            row.get("realIndex") == candidate["nativeIndex"] and
            row.get("realText") == candidate["text"]):
        return True, "verified-complete"
    return False, "coverage-" + str(row.get("kind") or "unknown")


def load_requests(path):
    raw = scores.read_bytes(path)
    document = scores.read_json(raw)
    if (not isinstance(document, dict) or document.get("formatVersion") != 1 or
            document.get("purpose") != "c1b-prefixed-natural-development" or
            document.get("frozenBeforeScoring") is not True or
            not isinstance(document.get("requests"), list) or
            not 1 <= len(document["requests"]) <= scores.MAX_REQUESTS):
        raise ValueError("unsupported pre-fixed C1-B request document")
    requests = document["requests"]
    if len({row.get("id") for row in requests}) != len(requests):
        raise ValueError("duplicate request id")
    for request in requests:
        if (not isinstance(request, dict) or not isinstance(request.get("id"), str) or
                not request["id"] or type(request.get("allowed")) is not bool or
                not isinstance(request.get("input"), str) or not request["input"] or
                not isinstance(request.get("coverageCaseId"), str) or not request["coverageCaseId"]):
            raise ValueError("invalid pre-fixed request")
        scores.normalize_snapshot(request.get("snapshot"))
    return raw, document


def validate_coverage(document):
    if (not isinstance(document, dict) or document.get("formatVersion") != 1 or
            not isinstance(document.get("casesDetail"), list)):
        raise ValueError("unsupported C1-A coverage report")
    cases = {}
    for case in document["casesDetail"]:
        if not isinstance(case, dict) or not isinstance(case.get("id"), str):
            raise ValueError("invalid C1-A coverage case")
        if case["id"] in cases:
            raise ValueError("duplicate C1-A coverage case")
        cases[case["id"]] = case
    return cases


def audit(bundle, requests_path, coverage_path):
    raw_requests, document = load_requests(requests_path)
    raw_coverage = scores.read_bytes(coverage_path)
    coverage = scores.read_json(raw_coverage)
    cases = validate_coverage(coverage)
    source = scores.ContextCountSource(bundle)
    metrics = Counter({
        key: 0 for key in (
            "requests", "naturalContextGroups", "sameSourceCorpusGroups",
            "sourceExcludedGroups", "sourceExcludedCandidates",
            "privacyDeniedGroups", "privacyDeniedCandidates",
            "invalidContextGroups", "unknownContextGroups", "unknownContextCandidates",
            "candidateSlots", "completeCoverageCandidates", "inputCoverageUnknownCandidates",
            "countHits", "missingCountCandidates", "qualifyingCandidates",
            "comparableCandidateGroups", "fullyComparableCandidateGroups",
            "duplicateTextQualifyingGroups", "shadowAttempted",
            "shadowAppliedGroups", "shadowFallbackGroups",
            "menuTruncatedGroups", "menuTotalCandidateSlots", "unscannedMenuCandidates",
            "sourceExcludedOrUnknownGroups", "missingOrUnknownCountCandidates",
        )
    })
    reasons = Counter()
    groups = []
    for request in document["requests"]:
        snapshot = request["snapshot"]
        identity = scores.normalize_snapshot(snapshot)
        context = request.get("context")
        allowed = request["allowed"]
        context_valid = scores.han(context)
        source_kind = source.kinds.get(context) if context_valid else None
        scored = source.score({
            "id": request["id"],
            "allowed": allowed,
            "context": context,
            "candidates": identity["candidates"],
        })
        case = cases.get(request["coverageCaseId"])
        rows = {}
        if case is not None:
            for row in case.get("rows", []):
                rows[(row.get("realIndex"), row.get("realText"))] = row
        coverage_input = {"input": request["input"], "identity": identity}
        details = []
        group = {
            "id": request["id"],
            "kind": request.get("kind"),
            "input": request["input"],
            "context": context,
            "allowed": allowed,
            "naturalContext": context_valid,
            "sourceKind": source_kind,
            "sourceReason": scored["reason"],
            "candidateSlots": len(identity["candidates"]),
            "completeCoverageCandidates": 0,
            "inputCoverageUnknownCandidates": 0,
            "countHits": 0,
            "missingCountCandidates": 0,
            "qualifyingCandidates": 0,
            "comparableCandidateGroup": False,
            "fullyComparableCandidateGroup": False,
            "candidates": details,
        }
        metrics["requests"] += 1
        metrics["candidateSlots"] += len(identity["candidates"])
        menu_total = request.get("menuTotalCandidates", len(identity["candidates"]))
        if request.get("menuTruncated"):
            metrics["menuTruncatedGroups"] += 1
        metrics["menuTotalCandidateSlots"] += menu_total
        metrics["unscannedMenuCandidates"] += max(0, menu_total - len(identity["candidates"]))
        if not context_valid:
            metrics["invalidContextGroups"] += 1
            reasons["invalid-context"] += 1
        elif not allowed:
            metrics["privacyDeniedGroups"] += 1
            metrics["privacyDeniedCandidates"] += len(identity["candidates"])
            reasons["privacy-denied"] += 1
        elif source_kind == "corpus":
            metrics["sameSourceCorpusGroups"] += 1
            reasons["corpus"] += 1
        elif source_kind in ("manual", "mixed", "generic"):
            metrics["sourceExcludedGroups"] += 1
            metrics["sourceExcludedCandidates"] += len(identity["candidates"])
            reasons["excluded-" + source_kind] += 1
        else:
            metrics["unknownContextGroups"] += 1
            metrics["unknownContextCandidates"] += len(identity["candidates"])
            reasons["excluded-unknown-context"] += 1
        if context_valid:
            metrics["naturalContextGroups"] += 1
        qualifying_texts = set()
        fully_qualified = len(identity["candidates"]) >= 2
        for candidate, score_row in zip(identity["candidates"], scored["scores"]):
            row = rows.get((candidate["nativeIndex"], candidate["text"]))
            covered, coverage_reason = complete_coverage(case, row, coverage_input, candidate)
            count = score_row["clippedSentenceCount"]
            qualifying = covered and count is not None
            if covered:
                metrics["completeCoverageCandidates"] += 1
                group["completeCoverageCandidates"] += 1
            else:
                metrics["inputCoverageUnknownCandidates"] += 1
                group["inputCoverageUnknownCandidates"] += 1
                reasons[coverage_reason] += 1
            if count is not None:
                metrics["countHits"] += 1
                group["countHits"] += 1
            elif scored["reason"] is None:
                metrics["missingCountCandidates"] += 1
                group["missingCountCandidates"] += 1
                reasons["missing-count"] += 1
            if qualifying:
                metrics["qualifyingCandidates"] += 1
                group["qualifyingCandidates"] += 1
                qualifying_texts.add(candidate["text"])
            else:
                fully_qualified = False
            details.append({
                "nativeIndex": candidate["nativeIndex"],
                "text": candidate["text"],
                "coverageVerified": covered,
                "coverageReason": coverage_reason,
                "clippedSentenceCount": count,
                "qualifying": qualifying,
            })
        comparable = group["qualifyingCandidates"] >= 2 and len(qualifying_texts) >= 2
        group["comparableCandidateGroup"] = comparable
        if comparable:
            metrics["comparableCandidateGroups"] += 1
        if len(qualifying_texts) < group["qualifyingCandidates"]:
            metrics["duplicateTextQualifyingGroups"] += 1
        group["fullyComparableCandidateGroup"] = fully_qualified
        if fully_qualified:
            metrics["fullyComparableCandidateGroups"] += 1
        shadow = source.shadow_score(
            snapshot, context, allowed=allowed, permission_revision=0, now_ms=0, deadline_ms=1000)
        decision = scores.apply_shadow_result(
            shadow, snapshot, allowed=allowed, permission_revision=0, now_ms=0)
        group["shadow"] = {
            "identity": shadow["identity"],
            "reason": shadow["reason"],
            "shadowApplied": shadow["shadowApplied"],
            "shadowOrderChanged": shadow["shadowOrderChanged"],
            "candidateOrderChanged": False,
            "decisionApplied": decision["applied"],
            "decisionReason": decision["reason"],
            "decisionOrderChanged": decision["shadowOrderChanged"],
        }
        metrics["shadowAttempted"] += 1
        if decision["applied"]:
            metrics["shadowAppliedGroups"] += 1
        else:
            metrics["shadowFallbackGroups"] += 1
            reasons["shadow:" + str(decision["reason"])] += 1
        groups.append(group)
    metrics["sourceExcludedOrUnknownGroups"] = (
        metrics["sourceExcludedGroups"] + metrics["unknownContextGroups"])
    metrics["missingOrUnknownCountCandidates"] = (
        metrics["missingCountCandidates"] + metrics["unknownContextCandidates"])
    blocking = metrics["comparableCandidateGroups"] == 0
    return {
        "kind": "offline-c1b-context-shadow-audit",
        "formatVersion": 1,
        "preFixedRequestsSha256": hashlib.sha256(raw_requests).hexdigest(),
        "preFixedRequestsPurpose": document.get("purpose"),
        "preFixedRequestsSource": document.get("source"),
        "coverageEvidence": {
            "sha256": hashlib.sha256(raw_coverage).hexdigest(),
            "datasetId": coverage.get("datasetId"),
            "datasetSha256": coverage.get("datasetSha256"),
            "kind": "c1-a-frozen-coverage-report",
        },
        "sourceAudit": source.audit,
        "scoreUnit": "clipped-distinct-normalized-training-sentence-count",
        "metrics": dict(metrics),
        "reasonCounts": dict(reasons),
        "threshold": {
            "requiredComparableCandidatesPerGroup": 2,
            "requiredComparableGroups": 1,
            "comparableCandidateGroups": metrics["comparableCandidateGroups"],
            "passed": not blocking,
        },
        "blocking": {
            "dataInsufficient": blocking,
            "summary": (
                "No request has at least two identity-explicit, independently complete-coverage "
                "candidates with same-context same-source counts; keep shadow offline."
                if blocking else
                "At least one comparable candidate group exists; shadow remains test/offline only."
            ),
            "canAdvanceToC1C": False,
        },
        "candidateOrderChanged": False,
        "productIntegrated": False,
        "qualityEvaluated": False,
        "directEnergyMeasured": False,
        "groups": groups,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--requests", type=Path, required=True)
    parser.add_argument("--coverage", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        result = audit(args.bundle, args.requests, args.coverage)
        result["toolSha256"] = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
        with args.output.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(result, ensure_ascii=False, sort_keys=True, indent=2) + "\n")
        print(json.dumps({
            "metrics": result["metrics"],
            "threshold": result["threshold"],
            "blocking": result["blocking"],
        }, ensure_ascii=False, sort_keys=True))
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f"c1b-context-audit: {error}\n")


if __name__ == "__main__":
    main()
