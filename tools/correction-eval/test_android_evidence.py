# SPDX-License-Identifier: LGPL-2.1-or-later
import unittest

from verify_android_evidence import deployed_parameters, verify_parameters


class AndroidEvidenceTest(unittest.TestCase):
    def test_rime_quoted_negative_integers_are_checked_numerically(self):
        actual = deployed_parameters('grammar:\n  penalty: "-14"\n  language: "qwen-zh-hans"\n'
                                     'translator:\n  max_homophones: 8\n  contextual_suggestions: false\n')
        verify_parameters(actual, {'grammar/penalty': -14, 'grammar/language': 'qwen-zh-hans',
                                  'translator/max_homophones': 8,
                                  'translator/contextual_suggestions': False})

    def test_missing_wrong_and_malformed_parameters_fail(self):
        for value in (None, '-13', '-14x', '-14.0', False, -14.0):
            with self.assertRaises(AssertionError):
                verify_parameters({'grammar/penalty': value}, {'grammar/penalty': -14})
        with self.assertRaises(AssertionError):
            verify_parameters({'translator/contextual_suggestions': 0},
                              {'translator/contextual_suggestions': False})


if __name__ == '__main__':
    unittest.main()
