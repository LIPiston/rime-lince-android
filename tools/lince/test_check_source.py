# SPDX-License-Identifier: LGPL-2.1-or-later
import subprocess
import unittest
from unittest.mock import patch
import check_source


class UpstreamCheckTest(unittest.TestCase):
    def response(self, commit):
        return subprocess.CompletedProcess([], 0, commit + '\trefs/heads/main\n')

    def test_latest_commit_is_required_and_query_is_bounded(self):
        commit = 'a' * 40
        with patch.object(check_source.subprocess, 'run', return_value=self.response(commit)) as run:
            check_source.check_upstream(commit)
        self.assertEqual(['git', 'ls-remote', '--exit-code'], run.call_args.args[0][:3])
        self.assertEqual(30, run.call_args.kwargs['timeout'])
        self.assertEqual('0', run.call_args.kwargs['env']['GIT_TERMINAL_PROMPT'])

    def test_stale_commit_fails_with_both_versions_and_update_guidance(self):
        with patch.object(check_source.subprocess, 'run', return_value=self.response('b' * 40)):
            with self.assertRaisesRegex(ValueError, 'resourceEpoch') as error:
                check_source.check_upstream('a' * 40)
        self.assertIn('a' * 40, str(error.exception))
        self.assertIn('b' * 40, str(error.exception))

    def test_network_timeout_failure_and_ambiguous_response_never_pass(self):
        for error in (subprocess.TimeoutExpired('git', 30), subprocess.CalledProcessError(128, 'git'),
                      FileNotFoundError('git')):
            with self.subTest(error=error), patch.object(check_source.subprocess, 'run', side_effect=error):
                with self.assertRaisesRegex(ValueError, '检查网络'):
                    check_source.check_upstream('a' * 40)
        for output in ('', 'bad\trefs/heads/main', 'a' * 40 + '\trefs/heads/other',
                       self.response('a' * 40).stdout * 2):
            with self.subTest(output=output), patch.object(check_source.subprocess, 'run',
                    return_value=subprocess.CompletedProcess([], 0, output)):
                with self.assertRaisesRegex(ValueError, '响应无效'):
                    check_source.check_upstream('a' * 40)
