#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Unit tests for offline neural distillation candidate mining and LCP1 encoding."""
import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import distill_to_lcp1
import eval_lcp1_offline
import export_lcp1
import mine_distill_candidates


class TestNeuralDistill(unittest.TestCase):
    def test_split_determinism_and_aishell_match(self):
        # AISHELL acceptance rule must match conservative_pair_rerank.py
        import conservative_pair_rerank  # noqa: F401
        for spk in ("S0002", "S0208", "S0999"):
            import hashlib
            expected_dev = int(hashlib.sha256(spk.encode("utf-8")).hexdigest()[:8], 16) % 100 >= 20
            self.assertEqual(mine_distill_candidates.is_aishell_dev(spk), expected_dev)

    def test_score_group_alpha(self):
        rec = {
            "candidates": ["处女座", "处女作"],
            "condLL": {"处女座": -12.0, "处女作": -6.0},
            "uniLL": {"处女座": -9.0, "处女作": -10.0},
        }
        ranked, scores, best, margin = distill_to_lcp1.score_group(rec, alpha=0.0)
        self.assertEqual(best, "处女作")
        self.assertAlmostEqual(margin, 6.0, places=5)
        ranked2, _, best2, margin2 = distill_to_lcp1.score_group(rec, alpha=0.5)
        self.assertEqual(best2, "处女作")
        self.assertAlmostEqual(margin2, 6.5, places=5)

    def test_distill_filters_contradicted_emp_and_encodes_lcp1(self):
        with tempfile.TemporaryDirectory() as td:
            d = Path(td)
            emp_path = d / "emp.json"
            emp_path.write_text(json.dumps({
                "table": {
                    "你知道": {"都由": 2, "其他": 3},
                    "他的": {"处女作": 1},
                }
            }, ensure_ascii=False), encoding="utf-8")
            obs_path = d / "obs.jsonl"
            obs_path.write_text("\n".join([
                json.dumps({
                    "context": "你知道",
                    "pinyin": "dou you",
                    "candidates": ["都有", "都由"],
                    "empCounts": {"都有": 0, "都由": 2},
                    "condLL": {"都有": -2.0, "都由": -8.5},
                    "uniLL": {"都有": -5.0, "都由": -9.0},
                }, ensure_ascii=False),
                json.dumps({
                    "context": "他的",
                    "pinyin": "chu nv zuo",
                    "candidates": ["处女座", "处女作"],
                    "empCounts": {"处女座": 0, "处女作": 1},
                    "condLL": {"处女座": -10.0, "处女作": -4.0},
                    "uniLL": {"处女座": -8.0, "处女作": -9.0},
                }, ensure_ascii=False),
            ]) + "\n", encoding="utf-8")

            table, stats = distill_to_lcp1.build_distilled_table(
                emp_counts_path=emp_path,
                observed_scores_path=obs_path,
                expanded_scores_path=None,
                mode="hybrid_all",
                alpha=0.0,
                min_emp_keep=2,
                emp_keep_max_contradict=3.0,
                obs_margin_tau=1.0,
                obs_emp1_margin_tau=1.5,
                exp_margin_tau=2.5,
                exp_min_cond_ll=-12.0,
                max_pairs_per_ctx=0,
                keep_emp_only=True,
                score_mode="hybrid",
            )
            # Noisy contradicted empirical pair MUST be dropped
            self.assertNotIn("都由", table.get("你知道", {}))
            # Uncontradicted empirical pair MUST be kept
            self.assertIn("其他", table.get("你知道", {}))
            # High-margin teacher-verified winner (both zero-emp and emp=1) MUST be present
            self.assertIn("都有", table.get("你知道", {}))
            self.assertIn("处女作", table.get("他的", {}))
            # Wire-compatible LCP1 round-trip
            raw = export_lcp1.encode_lcp1(table, min_count=2)
            dec_min, dec_table = export_lcp1.decode_lcp1(raw)
            self.assertEqual(dec_min, 2)
            self.assertEqual(dec_table, table)
            # Offline evaluator simulation check
            pred, applied, _ = eval_lcp1_offline.rerank_top5(
                "他的",
                [{"text": "处女座", "nativeIndex": 0}, {"text": "处女作", "nativeIndex": 1}],
                dec_table,
                dec_min,
            )
            self.assertTrue(applied)
            self.assertEqual(pred, "处女作")

    def test_same_length_guard_in_offline_eval(self):
        table = {"他在": {"在哪": 999}}
        pred, applied, _ = eval_lcp1_offline.rerank_top5(
            "他在",
            [{"text": "在哪里", "nativeIndex": 0}, {"text": "在哪", "nativeIndex": 1}],
            table,
            2,
        )
        self.assertFalse(applied)
        self.assertEqual(pred, "在哪里")

    def test_rival_closure_prune_keeps_protection_and_drops_noop(self):
        is_top1 = {"他的", "知道"}
        word_to_pys = {"他的": ["ta de"], "她的": ["ta de"], "知道": ["zhi dao"]}
        table = {
            "c1": {"知道": 5},                    # no rival -> drop!
            "c2": {"他的": 4, "她的": 2},          # has rival -> keep BOTH!
            "c3": {"她的": 3},                    # non-top1 -> keep!
        }
        pruned = distill_to_lcp1.rival_closure_prune(table, is_top1, word_to_pys)
        self.assertNotIn("c1", pruned)
        self.assertEqual(pruned["c2"], {"他的": 4, "她的": 2})
        self.assertEqual(pruned["c3"], {"她的": 3})


if __name__ == "__main__":
    unittest.main()
