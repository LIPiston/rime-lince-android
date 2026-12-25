import json
import tempfile
import unittest
from pathlib import Path

import m1_web_corpus as m1


class M1WebCorpusTest(unittest.TestCase):
    def _write_dict(self, directory: Path) -> Path:
        p = directory / "mini.dict.yaml"
        p.write_text(
            "---\nname: mini\n...\n"
            "明天\tming tian\n"
            "下午\txia wu\n"
            "开会\tkai hui\n"
            "确认\tque ren\n"
            "却认\tque ren\n"
            "一下\tyi xia\n"
            "清楚\tqing chu\n"
            "清除\tqing chu\n",
            encoding="utf-8",
        )
        return p

    def test_validates_dedups_isolates_sources_and_blocks_c1c(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dict_path = self._write_dict(root)
            q_tsv = root / "q.tsv"
            q_tsv.write_text(
                "id\ttopic_id\ttext\n"
                "q1\twork_sync\t明天下午开会\n"
                "q2\twork_sync\t明天下午开会。\n"  # dup after punctuation strip
                "q3\twork_sync\t请确认一下\n"
                "q4\twork_sync\tbad english 句子\n"  # rejected
                "q3\twork_sync\t说清楚\n",  # dup id
                encoding="utf-8",
            )
            d_tsv = root / "d.tsv"
            d_tsv.write_text(
                "id\ttopic_id\ttext\n"
                "d1\twork_sync\t明天下午开会，记得确认一下。\n"
                "d2\tstudy_tech\t说清楚\n",
                encoding="utf-8",
            )

            rows, pairs, report = m1.build_m1_bundle(
                inputs=[("synthetic-web-qwen", q_tsv), ("synthetic-web-doubao", d_tsv)],
                dict_paths=[dict_path],
            )
            self.assertEqual(report["totalAcceptedRows"], 4)
            self.assertEqual(report["totalRejectedRows"], 3)
            self.assertTrue(report["syntheticOnly"])
            self.assertFalse(report["naturalCorpusMerged"])
            self.assertFalse(report["independentAcceptanceEligible"])
            self.assertFalse(report["canAdvanceToC1C"])
            self.assertTrue(pairs["syntheticOnly"])
            self.assertFalse(pairs["naturalCorpusMerged"])
            self.assertIn("synthetic-web-qwen", pairs["sources"])
            self.assertIn("synthetic-web-doubao", pairs["sources"])
            # Sources stay strictly isolated in pair counts
            self.assertEqual(pairs["sources"]["synthetic-web-qwen"]["明天"]["下午"], 1)
            self.assertEqual(pairs["sources"]["synthetic-web-doubao"]["明天"]["下午"], 1)
            self.assertGreaterEqual(report["sourceStats"]["synthetic-web-qwen"]["multi_char_homophone_tokens"], 1)
            self.assertEqual(len(rows), 4)

    def test_main_refuses_overwrite_without_force(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            tsv = root / "synthetic-web-qwen__01.tsv"
            tsv.write_text("id\ttopic_id\ttext\nq1\tchat_reply\t好的我知道了\n", encoding="utf-8")
            out_dir = root / "out"
            rc = m1.main(["--input-dir", str(root), "--output-dir", str(out_dir)])
            self.assertEqual(rc, 0)
            self.assertTrue((out_dir / "m1-report.json").exists())
            data = json.loads((out_dir / "m1-report.json").read_text(encoding="utf-8"))
            self.assertFalse(data["canAdvanceToC1C"])
            with self.assertRaises(FileExistsError):
                m1.main(["--input-dir", str(root), "--output-dir", str(out_dir)])


if __name__ == "__main__":
    unittest.main()
