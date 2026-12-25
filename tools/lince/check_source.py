#!/usr/bin/env python3
"""Validate the checked-out source, optionally requiring the current upstream main."""
import argparse
import json
import os
import re
import subprocess
from pathlib import Path
from bundle import ROOT, provenance, encoded


def check_upstream(commit):
    from update_source import check_snapshot
    snapshot = check_snapshot()
    if snapshot is not None:
        if snapshot['commit'] != commit:
            raise ValueError('Resource checkout differs from the frozen build snapshot')
        print(f'rime-lince 使用本次构建快照：{commit}；序号 {snapshot["resourceEpoch"]}')
        return
    repository = json.loads((ROOT / 'rime/bundle-policy.json').read_text())['repository']
    reference = 'refs/heads/main'
    try:
        result = subprocess.run(['git', 'ls-remote', '--exit-code', repository, reference],
                                capture_output=True, text=True, timeout=30, check=True,
                                env={**os.environ, 'GIT_TERMINAL_PROMPT': '0'})
    except (OSError, subprocess.SubprocessError) as error:
        raise ValueError('无法检查 rime-lince 上游最新版；请检查网络后重试，尚未开始资源打包') from error
    lines = result.stdout.strip().splitlines()
    if len(lines) != 1 or not re.fullmatch(r'[a-f0-9]{40}\s+' + reference, lines[0]):
        raise ValueError('rime-lince 上游版本响应无效，尚未开始资源打包')
    latest = lines[0].split()[0]
    if latest != commit:
        raise ValueError(f'rime-lince 版本落后或不匹配：锁定 {commit}，上游 main {latest}。'
                         '请审查并更新子模块固定提交、资源策略及 resourceEpoch 后重新构建；'
                         '详见 docs/native/README.md')
    print(f'rime-lince 已是上游 main 最新版：{latest}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--release', action='store_true')
    parser.add_argument('--check-upstream', action='store_true')
    parser.add_argument('--stamp', type=Path)
    args = parser.parse_args()
    _, commit, dirty = provenance(args.release)
    if args.check_upstream:
        check_upstream(commit)
    if args.stamp:
        content = encoded(dict(commit=commit, dirty=dirty))
        args.stamp.parent.mkdir(parents=True, exist_ok=True)
        if not args.stamp.exists() or args.stamp.read_bytes() != content:
            args.stamp.write_bytes(content)


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        raise SystemExit(str(error))
