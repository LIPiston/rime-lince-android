#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Build the frozen C1-B natural-development request set.

The preceding contexts below are authored once, by hand, from the frozen
seed target words. They are never selected from the real Rime menu or from the
public count table. Candidate identities come only from the earlier frozen
capture; coverage is checked later, independently, by C1-A evidence.
"""

import argparse
import hashlib
import json
from pathlib import Path


MAX_CANDIDATES = 32

CONTEXTS = {
    "target-001": "第一次见面想对你说",
    "target-002": "在一起很久了今天想认真告诉你",
    "target-003": "我出生在",
    "target-004": "我正在学习",
    "target-005": "手机上安装了这个",
    "target-006": "大学毕业后我找到了一份",
    "target-007": "今天下午我有很多",
    "target-008": "去年夏天我去了",
    "target-009": "下个月我要去",
    "target-010": "收到你的礼物真的",
    "target-011": "火车要开了我们先说",
    "target-012": "这件事是我的错我要说",
    "target-013": "我今天一直很忙到现在还",
    "target-014": "这本书不是你的而是",
    "target-015": "明天一起吃饭的人有",
    "target-016": "作业我写完了现在",
    "target-017": "有时间的话明天",
    "target-018": "你问我还要不要去我说",
    "target-019": "现在先不说了等",
    "target-020": "你一直往前走就在",
    "target-021": "商店就在马路的",
    "target-022": "刚才有人给你打了",
    "target-023": "我昨天新买了一台",
    "target-024": "我去超市买了两个",
    "target-025": "有事请及时和我",
    "target-026": "来到我们学校非常",
    "target-027": "每天放学后我都认真",
    "target-028": "他是我最好的",
    "target-029": "寒假快到了我们有个长",
    "target-030": "我们决定出发的日期是",
    "target-031": "今天太晚了还是等",
    "target-032": "白天一直很忙到了",
    "target-033": "我每天六点起床一般",
    "target-034": "这个问题很难需要尽快",
    "target-035": "我们遇到了一个很大的",
    "target-036": "关于这个消息我早就",
    "normal-001": "第一次见面想对你说",
    "normal-002": "手机上安装了这个",
    "normal-003": "这本书不是你的而是",
    "protected-001": "刚才在办公室里",
    "protected-002": "手机里已经安装了这个",
    "protected-003": "这本书不是你的而是",
}


def han(text):
    return isinstance(text, str) and 1 <= len(text) <= 16 and all(
        0x3400 <= ord(c) <= 0x4DBF or 0x4E00 <= ord(c) <= 0x9FFF or
        0x20000 <= ord(c) <= 0x323AF for c in text)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=Path, required=True)
    parser.add_argument("--capture", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    seed_raw = args.seed.read_bytes()
    capture_raw = args.capture.read_bytes()
    seed = json.loads(seed_raw)
    capture = json.loads(capture_raw)
    captured = {case["id"]: case for case in capture["cases"]}
    requests = []
    for case in seed["cases"]:
        case_id = case["id"]
        context = CONTEXTS.get(case_id)
        if context is None or not han(context):
            raise ValueError(f"missing or invalid pre-written context: {case_id}")
        previous = captured.get(case_id)
        if previous is None or previous.get("input") != case.get("input"):
            raise ValueError(f"capture/seed mismatch: {case_id}")
        all_candidates = previous["candidates"]
        candidates = [
            {"nativeIndex": row["nativeIndex"], "text": row["text"]}
            for row in all_candidates[:MAX_CANDIDATES]
        ]
        requests.append({
            "id": case_id,
            "kind": case.get("kind"),
            "split": case.get("split"),
            "input": case["input"],
            "allowed": True,
            "context": context,
            "coverageCaseId": case_id,
            "menuTotalCandidates": len(all_candidates),
            "menuTruncated": len(all_candidates) > len(candidates),
            "snapshot": {
                "generation": 1,
                "revision": 1,
                "candidateVersion": 1,
                "schema": "lince",
                "candidates": candidates,
            },
        })
    if len(requests) != len(seed["cases"]) or len(requests) != len(captured):
        raise ValueError("request count mismatch")
    document = {
        "formatVersion": 1,
        "purpose": "c1b-prefixed-natural-development",
        "frozenBeforeScoring": True,
        "contextAuthoring": (
            "Hand-written synthetic development contexts keyed by frozen seed targets; "
            "authored without consulting real menus or count hits. Do not edit after first scoring."
        ),
        "source": {
            "seedSha256": hashlib.sha256(seed_raw).hexdigest(),
            "candidateCaptureSha256": hashlib.sha256(capture_raw).hexdigest(),
        },
        "requests": requests,
    }
    with args.output.open("x", encoding="utf-8") as stream:
        stream.write(json.dumps(document, ensure_ascii=False, indent=2, sort_keys=True) + "\n")


if __name__ == "__main__":
    main()
