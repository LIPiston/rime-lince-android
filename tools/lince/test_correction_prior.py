# SPDX-License-Identifier: LGPL-2.1-or-later
import io
import math
import struct
import unittest

from correction_prior import generate


class CorrectionPriorTest(unittest.TestCase):
    def decode(self, value):
        stream = io.BytesIO(value)
        self.assertEqual(b'LCP1', stream.read(4))
        count, = struct.unpack('>H', stream.read(2))
        labels = [stream.read(stream.read(1)[0]).decode() for _ in range(count)]
        costs = struct.unpack('>' + 'H' * (count + 1) * count, stream.read())
        return labels, costs

    def test_weighted_counts_and_conditional_smoothing(self):
        dictionary = '你好\tni hao\t100\n你呢\tni ne\t25\n'.encode()
        binary = generate(dictionary)
        labels, costs = self.decode(binary)
        self.assertEqual(['hao', 'ne', 'ni'], labels)
        self.assertEqual(binary, generate(dictionary))
        unigram = (10 + 1) / (30 + 3)
        self.assertEqual(round(-math.log(unigram) * 256), costs[0])
        self.assertEqual(round(-math.log((10 + 1000 * unigram) / 1015) * 256), costs[9])
        self.assertLess(costs[9], costs[10])

    def test_comments_headers_invalid_and_nonpositive_weights_do_not_train(self):
        valid = '你好\tni hao\t100\n'.encode()
        extra = '# 假词\tjia ci\t999\nname: test\n坏\tbu hao\tnan\n坏\tbu hao\tinf\n坏\tbu hao\t0\n坏\tbu hao\t-1\n坏\tbU hao\t1\n你\tni\t2\n'.encode()
        self.assertEqual(generate(valid), generate(extra + valid))
        with self.assertRaisesRegex(ValueError, 'syllabary'):
            generate(extra)


if __name__ == '__main__':
    unittest.main()
