"""Check JUnit reports; local expected skips require exact test identities and reasons."""
import argparse
import json
from pathlib import Path
import xml.etree.ElementTree as ET


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", nargs="?", type=Path,
                        default=Path("app/build/test-results/testDebugUnitTest"))
    parser.add_argument("--expected-skips", type=Path,
                        help='Local JSON object mapping exact "class#test" names to reasons')
    args = parser.parse_args()
    try:
        expected = {}
        if args.expected_skips:
            expected = json.loads(args.expected_skips.read_text(encoding="utf-8"))
            if not isinstance(expected, dict):
                raise ValueError("Expected skips must be a JSON object")
            for name, reason in expected.items():
                classname, separator, test = name.partition("#")
                if not classname or not separator or not test:
                    raise ValueError(f"Expected skip needs an exact class#test name: {name}")
                if not isinstance(reason, str) or not reason.strip():
                    raise ValueError(f"Expected skip needs a nonempty reason: {name}")

        totals = {key: 0 for key in ("tests", "failures", "errors", "skipped")}
        skipped = []
        reports = sorted(args.root.rglob("TEST-*.xml"))
        for report in reports:
            suite = ET.parse(report).getroot()
            counts = {key: int(suite.get(key, "0")) for key in totals}
            cases = suite.findall("testcase")
            skipped_cases = [case for case in cases if case.find("skipped") is not None]
            if (any(value < 0 for value in counts.values()) or
                    counts["tests"] != len(cases) or counts["skipped"] != len(skipped_cases)):
                raise ValueError(f"Inconsistent JUnit test/skip counts: {report}")
            for key in totals:
                totals[key] += counts[key]
            for case in skipped_cases:
                classname, name = case.get("classname", ""), case.get("name", "")
                if not classname or not name:
                    raise ValueError(f"Skipped test is missing its class or name: {report}")
                skipped.append(f"{classname}#{name}")

        executed = totals["tests"] - totals["skipped"]
        print({"report_files": len(reports), **totals, "executed": executed})
        for name in sorted(set(skipped) & expected.keys()):
            print(f"Expected skip: {name}: {expected[name]}")
        if not executed or totals["failures"] or totals["errors"]:
            raise ValueError("JUnit acceptance requires executed tests with no failures or errors")
        unexpected = set(skipped) - expected.keys()
        unused = expected.keys() - set(skipped)
        if unexpected or unused:
            raise ValueError(
                f"JUnit skip mismatch: unexpected={sorted(unexpected)}, unused={sorted(unused)}"
            )
        return 0
    except (OSError, ValueError, ET.ParseError) as error:
        print(f"FAIL: {error}")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
