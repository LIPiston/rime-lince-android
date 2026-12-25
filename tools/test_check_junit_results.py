"""Exercise strict JUnit acceptance and explicit local expected-skip receipts."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET


CHECKER = Path(__file__).with_name("check-junit-results.py").resolve()


class CheckJunitResultsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.workspace = Path(temporary.name)
        self.results = self.workspace / "app/build/test-results/testDebugUnitTest"
        self.results.mkdir(parents=True)

    def report(self, *statuses):
        suite = ET.Element("testsuite", {
            "tests": str(len(statuses)),
            "failures": str(statuses.count("failure")),
            "errors": str(statuses.count("error")),
            "skipped": str(statuses.count("skipped")),
        })
        for index, status in enumerate(statuses):
            case = ET.SubElement(suite, "testcase", {
                "classname": "example.Tests", "name": f"test{index}",
            })
            if status != "passed":
                ET.SubElement(case, status)
        path = self.results / "TEST-example.Tests.xml"
        ET.ElementTree(suite).write(path, encoding="utf-8", xml_declaration=True)
        return path

    def check(self, expected=None, default_root=False):
        command = [sys.executable, str(CHECKER)]
        if not default_root:
            command.append(str(self.results))
        if expected is not None:
            receipt = self.workspace / "expected-skips.json"
            receipt.write_text(json.dumps(expected, ensure_ascii=False), encoding="utf-8")
            command.extend(("--expected-skips", str(receipt)))
        return subprocess.run(command, cwd=self.workspace, capture_output=True, text=True)

    def test_existing_default_and_positional_root_commands_accept_executed_tests(self):
        self.report("passed")
        for default_root in (False, True):
            with self.subTest(default_root=default_root):
                result = self.check(default_root=default_root)
                self.assertEqual(0, result.returncode, result.stdout + result.stderr)
                self.assertIn("'executed': 1", result.stdout)

    def test_default_ci_mode_rejects_any_skip(self):
        self.report("passed", "skipped")
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unexpected=['example.Tests#test1']", result.stdout)

    def test_registered_skip_reports_exact_identity_and_reason(self):
        self.report("passed", "skipped")
        reason = "本轮只验证主机，设备环境另行验收"
        result = self.check({"example.Tests#test1": reason})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn(f"Expected skip: example.Tests#test1: {reason}", result.stdout)
        self.assertIn("'executed': 1", result.stdout)

    def test_one_expected_skip_does_not_allow_another(self):
        self.report("passed", "skipped", "skipped")
        result = self.check({"example.Tests#test1": "Requires a device"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unexpected=['example.Tests#test2']", result.stdout)

    def test_skip_identity_is_exact_not_a_pattern(self):
        self.report("passed", "skipped")
        result = self.check({"example.Tests#test*": "Not an exact identity"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unexpected=['example.Tests#test1']", result.stdout)
        self.assertIn("unused=['example.Tests#test*']", result.stdout)

    def test_unused_registration_fails(self):
        self.report("passed")
        result = self.check({"example.Tests#test0": "Previously unavailable"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unused=['example.Tests#test0']", result.stdout)

    def test_all_skipped_is_not_execution_even_when_registered(self):
        self.report("skipped")
        result = self.check({"example.Tests#test0": "Requires a device"})
        self.assertNotEqual(0, result.returncode)
        self.assertIn("requires executed tests", result.stdout)

    def test_failures_and_errors_still_fail_with_registered_skips(self):
        for status in ("failure", "error"):
            with self.subTest(status=status):
                self.report(status, "skipped")
                result = self.check({"example.Tests#test1": "Requires a device"})
                self.assertNotEqual(0, result.returncode)
                self.assertIn("no failures or errors", result.stdout)

    def test_no_reports_and_empty_suite_do_not_count_as_execution(self):
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("'report_files': 0", result.stdout)
        self.report()
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("'executed': 0", result.stdout)

    def test_skip_registration_requires_an_object_exact_name_and_nonempty_reason(self):
        self.report("passed")
        for expected in (
            [], {"missingSeparator": "Reason"}, {"#test": "Reason"},
            {"example.Tests#": "Reason"}, {"example.Tests#test0": " "},
            {"example.Tests#test0": None},
        ):
            with self.subTest(expected=expected):
                result = self.check(expected)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("FAIL:", result.stdout)

    def test_summary_cannot_hide_a_skip_or_invent_execution(self):
        for attribute, value in (("skipped", "0"), ("tests", "2")):
            with self.subTest(attribute=attribute):
                path = self.report("skipped")
                tree = ET.parse(path)
                tree.getroot().set(attribute, value)
                tree.write(path, encoding="utf-8")
                result = self.check({"example.Tests#test0": "Requires a device"})
                self.assertNotEqual(0, result.returncode)
                self.assertIn("Inconsistent JUnit", result.stdout)

    def test_reports_are_aggregated_without_losing_unexpected_skips(self):
        passed = self.report("passed")
        passed.rename(self.results / "TEST-passed.xml")
        self.report("skipped")
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("'report_files': 2", result.stdout)
        self.assertIn("unexpected=['example.Tests#test0']", result.stdout)

    def wrap_report(self, path, **attributes):
        root = ET.Element("testsuites", attributes)
        root.append(ET.parse(path).getroot())
        ET.ElementTree(root).write(path, encoding="utf-8", xml_declaration=True)
        return root

    def test_android_test_container_counts_each_case_once(self):
        path = self.report("passed", "passed")
        self.wrap_report(path, tests="2", failures="0", errors="0", skipped="0")
        result = self.check()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("'tests': 2", result.stdout)
        self.assertIn("'executed': 2", result.stdout)

    def test_multiple_nested_suites_preserve_skip_identities(self):
        passed = ET.parse(self.report("passed")).getroot()
        path = self.report("skipped")
        root = self.wrap_report(path)
        root.append(passed)
        ET.ElementTree(root).write(path, encoding="utf-8")
        self.wrap_report(path, tests="2", failures="0", errors="0", skipped="1")
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("unexpected=['example.Tests#test0']", result.stdout)
        result = self.check({"example.Tests#test0": "Explicit local skip"})
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("'executed': 1", result.stdout)

    def test_container_cannot_hide_failures_errors_or_skips(self):
        for status, key in (("failure", "failures"), ("error", "errors"), ("skipped", "skipped")):
            with self.subTest(status=status):
                path = self.report("passed", status)
                self.wrap_report(path, tests="2", failures="0", errors="0", skipped="0")
                result = self.check()
                self.assertNotEqual(0, result.returncode)
                self.assertIn(f"Inconsistent JUnit {key}", result.stdout)

    def test_valid_nested_failures_and_errors_are_still_rejected(self):
        for status in ("failure", "error"):
            with self.subTest(status=status):
                self.wrap_report(self.report("passed", status))
                result = self.check()
                self.assertNotEqual(0, result.returncode)
                self.assertIn("no failures or errors", result.stdout)

    def test_case_failure_cannot_be_hidden_by_suite_summary(self):
        for status, key in (("failure", "failures"), ("error", "errors")):
            with self.subTest(status=status):
                path = self.report(status)
                tree = ET.parse(path)
                tree.getroot().set(key, "0")
                tree.write(path, encoding="utf-8")
                self.wrap_report(path, tests="1", failures="0", errors="0", skipped="0")
                result = self.check()
                self.assertNotEqual(0, result.returncode)
                self.assertIn(f"Inconsistent JUnit {key}", result.stdout)

    def test_unknown_report_format_is_rejected(self):
        path = self.report("passed")
        tree = ET.parse(path)
        tree.getroot().tag = "report"
        tree.write(path, encoding="utf-8")
        result = self.check()
        self.assertNotEqual(0, result.returncode)
        self.assertIn("Unsupported JUnit root", result.stdout)


if __name__ == "__main__":
    unittest.main()
