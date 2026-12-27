# SPDX-License-Identifier: LGPL-2.1-or-later
"""Tests for production host replay protocol and aggregate alignment."""
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import usage_replay as replay
import test_usage_report as synthetic

ROOT = replay.REPO_ROOT


def make_profile(root: Path, *, marker=True, purpose=replay.PROFILE_PURPOSE, model=False):
    (root / "shared").mkdir(parents=True, exist_ok=True)
    (root / "user").mkdir(parents=True, exist_ok=True)
    if marker:
        (root / "user" / ".correction-eval-profile.json").write_text(
            json.dumps({"purpose": purpose, "schema": "lince", "model": model}), encoding="utf-8")
    return root


def variants_text(data, ms="1.5"):
    lines = []
    for raw, values in data.items():
        lines.append(f"RAW\t{raw}\t{ms}")
        for spelling, cost in values:
            lines.append(f"VAR\t{spelling}\t{cost}")
        lines.append("END")
    return "\n".join(lines) + "\n"


def wire(value):
    return value.encode("utf-8").hex()


def wire_fields(*values):
    return "\t".join(wire(value) for value in values)


def block(raw, *, offered=True, action_ms=10.0, menu=None, orig=None,
          top_pinyin="qzx", top_text="龘", orig_top="靐"):
    if menu is None:
        menu = [("靐", ""), ("龘", "纠错·qzx")] if offered else [("靐", "")]
    if orig is None:
        orig = [("靐", "LC1:0:3:-1.0")]
    top_p, top_t = (top_pinyin, top_text) if offered else ("", "")
    offered_flag = "1" if offered else "0"
    lines = [
        f"RAW\t{wire(raw)}\t{action_ms}",
        f"STATE\t0\t1\t0\t{len(menu)}",
    ]
    lines += [f"ORIG\t{wire_fields(text, comment)}" for text, comment in orig]
    lines += [f"MENU\t{wire_fields(text, comment)}" for text, comment in menu]
    lines.append("USAGE0\t" + wire_fields(raw, menu[0][0] if menu else "", "", "0",
                                             offered_flag, top_p, top_t, orig_top))
    lines.append("ENTERUSE\t" + wire_fields(raw, raw, "", "-1", offered_flag, top_p, top_t, orig_top))
    for index, (text, _) in enumerate(menu):
        lines.append("USAGE\t" + str(index) + "\t" + wire_fields(
            raw, text, "", str(index), offered_flag, top_p, top_t, orig_top))
    lines.append("END")
    return "\n".join(lines)


def observation(raw, count, offered, outcome, chosen, top_text, top_pinyin,
                orig_top, index=0, method="candidate"):
    return {
        "rawPinyin": raw, "count": count, "correctionOffered": offered,
        "correctionOutcome": outcome, "chosenText": chosen,
        "topCorrectionText": top_text, "topCorrectionPinyin": top_pinyin,
        "originalTopText": orig_top, "candidateIndex": index,
        "selectionMethod": method, "pinyinSyntax": "not_segmentable",
        "correctedPinyin": "", "autoCorrectionEnabled": True,
        "commitScope": "whole", "chosenScript": "cjk",
        "exactRawMatch": chosen == raw,
    }


class ReplayProtocolTest(unittest.TestCase):
    def test_protocol_marker_is_required_before_any_data(self):
        body = block("qzxqqq")
        valid = "MODEL_MAP\t(none)\nPROTOCOL\tengine-replay-v2\n" + body
        blocks, metadata = replay.parse_replay_output(valid, ["qzxqqq"])
        self.assertEqual(["MODEL_MAP\t(none)"], metadata["model_lines"])
        self.assertFalse(replay.model_loaded(metadata))
        self.assertTrue(replay.replay_offered(blocks["qzxqqq"]))
        self.assertEqual(1, replay.first_correction_position(blocks["qzxqqq"]))
        self.assertEqual(0, replay.first_text_index(blocks["qzxqqq"]["menu"], "靐"))

        with self.assertRaisesRegex(replay.ReplayError, "data before PROTOCOL"):
            replay.parse_replay_output(body, ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "missing PROTOCOL"):
            replay.parse_replay_output("MODEL_MAP\t(none)\n", ["qzxqqq"])
        for protocol in ("engine-replay-v0", "fixed-position-v1", ""):
            with self.assertRaisesRegex(replay.ReplayError, "unsupported replay protocol"):
                replay.parse_replay_output(f"PROTOCOL\t{protocol}\n" + body, ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "malformed PROTOCOL"):
            replay.parse_replay_output("PROTOCOL\n" + body, ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "duplicate PROTOCOL"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nPROTOCOL\tengine-replay-v2\n" + body,
                                       ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "MODEL_MAP after PROTOCOL"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nMODEL_MAP\t(none)\n" + body,
                                       ["qzxqqq"])

    def test_model_map_is_reported_without_paths(self):
        text = "MODEL_MAP\tloaded\n" \
               "PROTOCOL\tengine-replay-v2\n" + block("qzxqqq")
        _, metadata = replay.parse_replay_output(text, ["qzxqqq"])
        self.assertTrue(replay.model_loaded(metadata))
        self.assertNotIn("/tmp/", "\n".join(metadata["model_lines"]))

    def test_v2_text_framing_round_trips_unicode_tabs_and_newlines(self):
        raw = "qzxqqq"
        candidate = "今日\u200b\n甲\t乙"
        comment = "纠错 · qzx\n注释\t尾"
        text = "MODEL_MAP\t(none)\nPROTOCOL\tengine-replay-v2\n" + block(
            raw, offered=True, menu=[(candidate, comment)], top_pinyin="qzx",
            top_text=candidate, orig_top="原\n文\t尾")
        parsed, _ = replay.parse_replay_output(text, [raw])
        self.assertEqual([(candidate, comment)], parsed[raw]["menu"])
        self.assertEqual("原\n文\t尾", parsed[raw]["usage0"][7])

    def test_invalid_hex_and_invalid_utf8_are_rejected(self):
        body = block("qzxqqq")
        with self.assertRaisesRegex(replay.ReplayError, "hex-encoded UTF-8"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace("RAW\t717a78717171", "RAW\tnope"),
                ["qzxqqq"])
        invalid_utf8 = "PROTOCOL\tengine-replay-v2\n" + body.replace(
            f"MENU\t{wire('靐')}\t", "MENU\tff\t", 1)
        with self.assertRaisesRegex(replay.ReplayError, "hex-encoded UTF-8"):
            replay.parse_replay_output(invalid_utf8, ["qzxqqq"])

    def test_replay_structure_errors_are_rejected(self):
        body = block("qzxqqq")
        valid_usage = "USAGE0\t" + wire_fields("qzxqqq", "靐", "", "0", "1", "qzx", "龘", "靐")
        with self.assertRaisesRegex(replay.ReplayError, "ERR line"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nERR\tbegin\t3\n", ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "missing USAGE0"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + "\n".join(line for line in body.splitlines()
                                                            if not line.startswith("USAGE0")) + "\n",
                ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "candidateUsage line needs 8 fields"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace(valid_usage,
                    "USAGE0\t" + wire_fields("qzxqqq", "靐", "", "0", "1", "qzx", "龘")),
                ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "candidate index mismatch"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace(valid_usage,
                    "USAGE0\t" + wire_fields("qzxqqq", "靐", "", "1", "1", "qzx", "龘", "靐")),
                ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "top correction fields disagree"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace(valid_usage,
                    "USAGE0\t" + wire_fields("qzxqqq", "靐", "", "0", "1", "", "", "靐")),
                ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "chose a correction while not offered"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace(valid_usage,
                    "USAGE0\t" + wire_fields("qzxqqq", "靐", "qzx", "0", "0", "", "", "靐")),
                ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "END outside RAW block"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nEND\n", ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "ended inside a RAW block"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\n" + body.rsplit("END", 1)[0],
                                       ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "do not match requested raws"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\n" + body, ["qzxqqq", "qzxqqw"])
        with self.assertRaisesRegex(replay.ReplayError, "unexpected tag"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nBOGUS\t1\n", ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "duplicate RAW block"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\n" + body + "\n" + body, ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "RAW needs 3 fields"):
            replay.parse_replay_output("PROTOCOL\tengine-replay-v2\nRAW\tqzxqqq\n", ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "STATE fields must be integers"):
            replay.parse_replay_output(
                "PROTOCOL\tengine-replay-v2\n" + body.replace("STATE\t0\t1\t0\t2",
                                                              "STATE\t0\tx\t0\t2"),
                ["qzxqqq"])

    def test_variants_output_contract(self):
        parsed = replay.parse_variants_output(
            variants_text({"qzxqqq": [("qzxq", "1.25"), ("qz'x", "1.5")], "qbbz": []}),
            ["qzxqqq", "qbbz"])
        self.assertEqual([("qzxq", "1.25"), ("qz'x", "1.5")], parsed["qzxqqq"]["variants"])
        self.assertEqual([], parsed["qbbz"]["variants"])
        with self.assertRaisesRegex(replay.ReplayError, "missing 1"):
            replay.parse_variants_output(variants_text({"qzxqqq": []}), ["qzxqqq", "qbbz"])
        with self.assertRaisesRegex(replay.ReplayError, "RAW spelling was not requested"):
            replay.parse_variants_output(variants_text({"qzxqqq": [], "extra": []}), ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "duplicate RAW block"):
            replay.parse_variants_output(
                variants_text({"qzxqqq": []}) + variants_text({"qzxqqq": []}), ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "duplicate variant spelling"):
            replay.parse_variants_output(variants_text({"qzxqqq": [("qzxq", "1"), ("qzxq", "2")]}),
                                         ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "invalid variant spelling"):
            replay.parse_variants_output(variants_text({"qzxqqq": [("QZXQ", "1")]}), ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "finite non-negative number"):
            replay.parse_variants_output(variants_text({"qzxqqq": [("qzxq", "nan")]}), ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "unexpected tag"):
            replay.parse_variants_output("BOGUS\t1\n", ["qzxqqq"])
        with self.assertRaisesRegex(replay.ReplayError, "VAR outside RAW block"):
            replay.parse_variants_output("VAR\tqzxq\t1\n", ["qzxqqq"])

    def test_profile_marker_and_private_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            profile = make_profile(root / "profile", marker=False)
            with self.assertRaisesRegex(replay.ReplayError, "without readable disposable marker"):
                replay.read_profile_marker(profile)
            make_profile(root / "bad", purpose="other-purpose")
            with self.assertRaisesRegex(replay.ReplayError, "not created by prepare_profile.py"):
                replay.read_profile_marker(root / "bad")
            good = make_profile(root / "good", model={"file": "model.gram"})
            self.assertEqual({"file": "model.gram"}, replay.read_profile_marker(good)["model"])

        self.assertEqual((ROOT / "build" / "usage-report.json").resolve(),
                         replay.check_private_output(Path("build/usage-report.json")))
        self.assertEqual((ROOT / "docs/testing/usage-report.json").resolve(),
                         replay.check_private_output(Path("docs/testing/usage-report.json")))
        for path in (Path("tools/correction-eval/private.json"), Path("/tmp/private.json"),
                     ROOT / "README.md"):
            with self.subTest(path=path), self.assertRaisesRegex(replay.ReplayError, "outside ignored"):
                replay.check_private_output(path)
        (ROOT / "build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as directory:
            target = Path(directory) / "details.json"
            written = replay.write_private_output(target, {"ok": True})
            self.assertEqual(target.resolve(), written)
            self.assertEqual({"ok": True}, json.loads(target.read_text(encoding="utf-8")))
            with self.assertRaisesRegex(replay.ReplayError, "refusing to overwrite"):
                replay.write_private_output(target, {"ok": False})
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / "private.json"
            with self.assertRaisesRegex(replay.ReplayError, "outside ignored"):
                replay.write_private_output(target, {"ok": True})


class ReplayAlignmentTest(unittest.TestCase):
    def test_prefix_penalty_changes_only_prefix_variant_costs(self):
        variants = {
            "qzxqqq": {"variants": [("qzxq", "1.5"), ("qzxx", "2.0")]},
            "qbbz": {"variants": [("qbbz", "0")]},
        }
        text = replay.variants_to_replay_input(["qzxqqq", "qbbz"], variants, 0.75)
        self.assertIn("qzxq\t2.25", text)
        self.assertIn("qzxx\t2", text)
        self.assertIn("qbbz\t0", text)

    def test_prefix_penalty_reports_kept_and_accepted_first_screen_tradeoff(self):
        rows = [
            observation("qzxqqq", 4, True, "kept_original_over_correction", "靐", "龘", "qzxq", "靐"),
            observation("qzxxxx", 2, True, "accepted_correction", "龘", "龘", "qzxx", "靐"),
        ]
        rows[1]["correctedPinyin"] = "qzxx"
        baseline, _ = replay.parse_replay_output(
            "PROTOCOL\tengine-replay-v2\n" + block(
                "qzxqqq", menu=[("靐", ""), ("龘", "纠错 · qzxq")], top_pinyin="qzxq", top_text="龘")
            + "\n" + block(
                "qzxxxx", menu=[("龘", "纠错 · qzxx"), ("靐", "")], top_pinyin="qzxx", top_text="龘"),
            ["qzxqqq", "qzxxxx"])
        penalized, _ = replay.parse_replay_output(
            "PROTOCOL\tengine-replay-v2\n" + block("qzxqqq", offered=False, menu=[("靐", ""), ("龘", "")])
            + "\n" + block("qzxxxx", offered=False, menu=[("靐", ""), ("龘", "")]),
            ["qzxqqq", "qzxxxx"])
        summary = replay.prefix_penalty_summary(rows, baseline, penalized)
        self.assertEqual(4, summary["kept_prefix_top"]["removed_from_first_screen"])
        self.assertEqual(2, summary["accepted_prefix_target"]["lost_from_first_screen"])

    def test_alignment_summary_and_rendering(self):
        rows = [
            observation("qzxa", 2, True, "accepted_correction", "龘", "龘", "qzx", "靐", 1),
            observation("qzxb", 3, False, "raw_enter", "qzxb", "", "", "qzxb", -1, "enter"),
            observation("qzxc", 5, True, "kept_original_over_correction", "爨", "爨", "qzx", "齉", 0),
            observation("qzxd", 1, False, "no_correction_offered", "贔", "", "", "贔", 0),
            observation("qzxe", 1, True, "kept_original_over_correction", "鱻", "鱻", "qzy", "麤", 0),
        ]
        text_blocks = [
            block("qzxa", offered=True, menu=[("靐", ""), ("龘", "纠错·qzx"), ("飍", "")],
                  top_pinyin="qzx", top_text="龘", orig_top="靐", action_ms=10.0),
            block("qzxb", offered=True, menu=[("鱻", "纠错·qzy"), ("qzxb", "")],
                  top_pinyin="qzy", top_text="鱻", orig_top="贔", action_ms=20.0),
            block("qzxc", offered=False, menu=[("齉", ""), ("爨", "")],
                  orig_top="齉", action_ms=30.0),
            block("qzxd", offered=True, menu=[("麤", "纠错·qzy"), ("贔", "")],
                  top_pinyin="qzy", top_text="麤", orig_top="贔", action_ms=45.0),
            block("qzxe", offered=False, menu=[("麤", "")], orig_top="麤", action_ms=5.0),
        ]
        blocks, metadata = replay.parse_replay_output(
            "MODEL_MAP\t(none)\nPROTOCOL\tengine-replay-v2\n" + "\n".join(text_blocks),
            [row["rawPinyin"] for row in rows])
        summary = replay.alignment_summary(rows, blocks)
        self.assertEqual([1, 2], summary["offered_matrix"]["both_true"])
        self.assertEqual([2, 6], summary["offered_matrix"]["observed_only"])
        self.assertEqual([2, 4], summary["offered_matrix"]["replay_only"])
        self.assertEqual([0, 0], summary["offered_matrix"]["both_false"])
        self.assertEqual([1, 2], summary["top_correction_text"]["equal"])
        self.assertEqual([0, 0], summary["top_correction_text"]["different"])
        self.assertEqual([1, 2], summary["top_correction_pinyin"]["equal"])
        self.assertEqual([4, 9], summary["original_top"]["equal"])
        self.assertEqual([1, 3], summary["original_top"]["different"])
        self.assertEqual([2, 4], summary["first_positions"]["0"])
        self.assertEqual([1, 2], summary["first_positions"]["1-2"])
        self.assertEqual([2, 6], summary["first_positions"]["none"])
        self.assertEqual([1, 2], summary["first_positions_by_outcome"]["accepted_correction"]["1-2"])
        self.assertEqual([1, 3], summary["first_positions_by_outcome"]["raw_enter"]["0"])
        self.assertEqual([1, 1],
                         summary["first_positions_by_outcome"]["no_correction_offered"]["0"])
        self.assertEqual([1, 2], summary["chosen_location"]["accepted_correction"]["correction_only"])
        self.assertEqual([1, 5], summary["chosen_location"]["kept_original_over_correction"]["original_only"])
        self.assertEqual([1, 1], summary["chosen_location"]["kept_original_over_correction"]["absent"])
        self.assertEqual([1, 1], summary["chosen_location"]["no_correction_offered"]["original_only"])
        self.assertEqual([1, 3], summary["enter_excluded"])
        self.assertEqual([3, 8], summary["chosen_index"]["compared"])
        self.assertEqual([1, 2], summary["chosen_index"]["equal"])

        metadata = {"protocol": replay.REPLAY_PROTOCOL, "model_lines": ["MODEL_MAP\t(none)"]}
        text = "\n".join(replay.render_alignment("off", metadata, blocks, summary, False))
        self.assertIn("Replay alignment: profile=off", text)
        self.assertIn("process model loaded: no; marker model: no", text)
        self.assertIn("action(19) latency ms: mean=22.00 p50=20.00 max=45.00 over24ms=2/5", text)
        self.assertIn("both_true=1/5 rows, 2/12 sel (16.7%)", text)
        self.assertIn("observed_only=2/5 rows, 6/12 sel (50.0%)", text)
        self.assertIn("replay_only=2/5 rows, 4/12 sel (33.3%)", text)
        self.assertIn("top correction text == observed: 1/1 rows, 2/2 sel (100.0%)", text)
        self.assertIn("originalTopText == observed: 4/5 rows, 9/12 sel (75.0%)", text)
        self.assertIn("Enter observations excluded: 1 rows, 3 sel", text)
        self.assertIn("chosen candidateIndex == replay menu index: 1/3 rows, 2/8 sel (25.0%)", text)

        latency = replay.latency_summary(blocks)
        self.assertEqual(5, latency["count"])
        self.assertAlmostEqual(22.0, latency["mean"])
        self.assertAlmostEqual(20.0, latency["p50"])
        self.assertAlmostEqual(45.0, latency["max"])
        self.assertEqual(2, latency["over24ms"])

        details = "\n".join(replay.render_details("off", rows, blocks, 2))
        self.assertIn("showing 2 of 5 rows", details)
        self.assertIn("qzxc", details)
        self.assertIn("qzxb", details)
        self.assertNotIn("qzxa", details)
        payload = replay.detail_payload(rows, blocks, 1)
        self.assertEqual(1, len(payload))
        self.assertEqual("qzxc", payload[0]["observed"]["rawPinyin"])
        self.assertIsNone(payload[0]["replay"]["firstCorrectionPosition"])


class ReplayCliTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.root = Path(self._tmp.name)
        self.source = self.root / "usage.json"
        self.source.write_text(json.dumps(synthetic.export(synthetic.rows()), ensure_ascii=False),
                               encoding="utf-8")
        self.variants = self.root / "variants.jar"
        self.variants.write_bytes(b"jar")
        self.replay_binary = self.root / "engine_replay"
        self.replay_binary.write_bytes(b"bin")
        self.plugins = self.root / "plugins"
        self.plugins.mkdir()
        self.profile = make_profile(self.root / "profile")

    def tearDown(self):
        self._tmp.cleanup()

    def base_args(self, *extra):
        return [
            "--source", str(self.source), "--variants", str(self.variants),
            "--replay", str(self.replay_binary), "--plugins", str(self.plugins),
            "--profile-off", str(self.profile), *extra,
        ]

    def test_main_aggregate_details_and_private_output(self):
        raws = sorted({row["rawPinyin"] for row in synthetic.rows()})
        variants = {raw: {"search_ms": 1.0, "variants": []} for raw in raws}
        blocks = {raw: {
            "raw": raw, "action_ms": 1.0, "state": (0, 1, 0, 1),
            "orig": [("龘", "")], "menu": [("龘", "")],
            "usage0": [raw, "龘", "", "0", "0", "", "", "龘"], "enter": [], "usage": {},
            "line": 1,
        } for raw in raws}
        metadata = {"protocol": replay.REPLAY_PROTOCOL, "model_lines": ["MODEL_MAP\t(none)"]}

        def run_main(extra):
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.object(replay, "run_production_search", return_value=variants), \
                    patch.object(replay, "run_replay", return_value=(blocks, metadata)), \
                    contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                status = replay.main(self.base_args(*extra))
            return status, stdout.getvalue(), stderr.getvalue()

        status, output, error = run_main([])
        self.assertEqual(0, status, error)
        self.assertIn("Correction usage replay", output)
        self.assertIn("Replay alignment: profile=off", output)
        self.assertIn("protocol: engine-replay-v2", output)
        self.assertNotIn("Local per-example details", output)
        for private in ("qzxqqq", "qbbz", "qccz", "爨", "麤"):
            self.assertNotIn(private, output)

        status, output, error = run_main(["--details", "1"])
        self.assertEqual(0, status, error)
        self.assertIn("Local per-example details: profile=off", output)
        self.assertIn("showing 1 of 6 rows", output)
        self.assertIn("qz", output)
        self.assertNotIn("qbbz", output)

        (ROOT / "build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as directory:
            aggregate_path = Path(directory) / "aggregate.json"
            status, output, error = run_main(["--output", str(aggregate_path)])
            self.assertEqual(0, status, error)
            payload = json.loads(aggregate_path.read_text(encoding="utf-8"))
            self.assertEqual("lince-correction-usage-replay-report-v1", payload["format"])
            self.assertNotIn("details", payload)
            for private in ("qzxqqq", "qbbz", "qccz"):
                self.assertNotIn(private, aggregate_path.read_text(encoding="utf-8"))
            detail_path = Path(directory) / "details.json"
            status, output, error = run_main(["--details", "0", "--output", str(detail_path)])
            self.assertEqual(0, status, error)
            payload = json.loads(detail_path.read_text(encoding="utf-8"))
            self.assertIn("details", payload)
            self.assertEqual(6, len(payload["details"]["off"]))
            self.assertIn("qbbz", detail_path.read_text(encoding="utf-8"))

    def test_main_rejects_bad_profiles_outputs_and_sources_before_search(self):
        def run_bad(args):
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.object(replay, "run_production_search") as search, \
                    patch.object(replay, "run_replay") as run, \
                    contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
                status = replay.main(args)
            self.assertFalse(search.called)
            self.assertFalse(run.called)
            return status, stderr.getvalue()

        status, error = run_bad(self.base_args("--output", str(ROOT / "tools/correction-eval/forbidden.json")))
        self.assertEqual(2, status)
        self.assertIn("outside ignored build/ or docs/testing/", error)

        (ROOT / "build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=ROOT / "build") as directory:
            existing = Path(directory) / "existing.json"
            existing.write_text("{}", encoding="utf-8")
            status, error = run_bad(self.base_args("--output", str(existing)))
            self.assertEqual(2, status)
            self.assertIn("refusing to overwrite existing output", error)
            self.assertEqual("{}", existing.read_text(encoding="utf-8"))

        missing_profile = make_profile(self.root / "missing-profile", marker=False)
        args = self.base_args()
        args[args.index("--profile-off") + 1] = str(missing_profile)
        status, error = run_bad(args)
        self.assertEqual(2, status)
        self.assertIn("without readable disposable marker", error)

        bad_source = self.root / "bad.json"
        bad_source.write_text(json.dumps(synthetic.export(synthetic.rows(), format="v1")),
                              encoding="utf-8")
        args = self.base_args()
        args[args.index("--source") + 1] = str(bad_source)
        status, error = run_bad(args)
        self.assertEqual(2, status)
        self.assertIn("unsupported format", error)

        args = self.base_args()
        args[args.index("--plugins") + 1] = str(self.root / "no-plugins")
        status, error = run_bad(args)
        self.assertEqual(2, status)
        self.assertIn("plugin directory not found", error)


if __name__ == "__main__":
    unittest.main()
