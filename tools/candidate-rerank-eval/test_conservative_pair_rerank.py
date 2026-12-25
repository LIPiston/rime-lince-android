import unittest

import conservative_pair_rerank as cpr


def _snap(**overrides):
    base = {
        "generation": 10,
        "revision": 3,
        "candidateVersion": 7,
        "schema": "lince",
        "permissionAllowed": True,
        "permissionRevision": 2,
        "context": "不动产",
        "candidates": [
            {"text": "等级", "nativeIndex": 0},
            {"text": "登记", "nativeIndex": 1},
            {"text": "等及", "nativeIndex": 4},
        ],
    }
    base.update(overrides)
    return base


class ConservativePairRerankTest(unittest.TestCase):
    def test_reorders_only_with_strict_evidence_and_preserves_native_index(self) -> None:
        table = {"不动产": {"登记": 41, "等级": 1}}
        snap = _snap()
        prop = cpr.shadow_rerank(snap, table, min_count=2)
        self.assertTrue(prop["applied"])
        self.assertEqual([c["nativeIndex"] for c in prop["displayOrder"]], [1, 0, 4])
        self.assertEqual([c["text"] for c in prop["displayOrder"]], ["登记", "等级", "等及"])
        applied = cpr.apply_if_current(snap, prop)
        self.assertTrue(applied["applied"])
        self.assertEqual(applied["displayOrder"][0]["nativeIndex"], 1)

    def test_ties_and_below_min_count_keep_original_order(self) -> None:
        snap = _snap()
        tie = cpr.shadow_rerank(snap, {"不动产": {"等级": 5, "登记": 5}}, min_count=2)
        self.assertFalse(tie["applied"])
        self.assertEqual(tie["reason"], "no-strict-evidence-over-top1")
        low = cpr.shadow_rerank(snap, {"不动产": {"登记": 1}}, min_count=2)
        self.assertFalse(low["applied"])

    def test_privacy_denied_and_stale_snapshot_are_rejected(self) -> None:
        table = {"不动产": {"登记": 41}}
        denied = cpr.shadow_rerank(_snap(permissionAllowed=False), table)
        self.assertFalse(denied["applied"])
        self.assertEqual(denied["reason"], "permission-denied")

        prop = cpr.shadow_rerank(_snap(), table)
        stale_gen = cpr.apply_if_current(_snap(generation=11), prop)
        self.assertFalse(stale_gen["applied"])
        self.assertEqual(stale_gen["reason"], "stale-generation")
        revoked = cpr.apply_if_current(_snap(permissionAllowed=False), prop)
        self.assertFalse(revoked["applied"])
        self.assertEqual(revoked["reason"], "permission-revoked")
        mismatched = cpr.apply_if_current(
            _snap(candidates=[{"text": "等级", "nativeIndex": 0}, {"text": "别的", "nativeIndex": 1}]),
            prop,
        )
        self.assertFalse(mismatched["applied"])
        self.assertEqual(mismatched["reason"], "candidate-set-mismatch")


if __name__ == "__main__":
    unittest.main()
