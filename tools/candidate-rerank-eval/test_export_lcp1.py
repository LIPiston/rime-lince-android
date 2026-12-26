# SPDX-License-Identifier: LGPL-2.1-or-later
import unittest

import export_lcp1


class ExportLcp1Test(unittest.TestCase):
    def test_round_trip_and_sorting(self) -> None:
        table = {
            "周边": {"景点": 38, "经典": 2},
            "不动产": {"登记": 41, "等级": 1},
            "地址": {"在哪里": 500, "在哪": 100},
        }
        blob = export_lcp1.encode_lcp1(table, min_count=2)
        min_count, decoded = export_lcp1.decode_lcp1(blob)
        self.assertEqual(min_count, 2)
        self.assertEqual(
            decoded,
            {
                "周边": {"景点": 38, "经典": 2},
                "不动产": {"登记": 41},
                "地址": {"在哪里": 500, "在哪": 100},
            },
        )

    def test_rejects_corrupt_magic_and_truncation(self) -> None:
        blob = export_lcp1.encode_lcp1({"你好": {"世界": 5}}, min_count=2)
        with self.assertRaises(ValueError):
            export_lcp1.decode_lcp1(blob[:-1])
        with self.assertRaises(ValueError):
            export_lcp1.decode_lcp1(b"BAD!" + blob[4:])


if __name__ == "__main__":
    unittest.main()
