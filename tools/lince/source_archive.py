#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Snapshot intended Android sources and expanded fixed submodules, without local secrets."""
import argparse
import gzip
import io
import json
import os
import subprocess
import tarfile
from pathlib import Path

from bundle import ROOT, encoded, git, provenance, safe, sha
from update_source import check_snapshot

MARKER = 'SOURCE_ARCHIVE.json'
NEW_ROOTS = ('tools/lince/', 'rime/android/', 'branding/', 'docs/notices/', 'app/licenses/libraries/', 'app/licenses/licenses/', 'app/src/main/java/org/fcitx/fcitx5/android/input/panel/',
             'app/src/main/res/drawable-xxxhdpi/', 'app/src/main/res/mipmap-mdpi/',
             'app/src/main/res/mipmap-hdpi/', 'app/src/main/res/mipmap-xhdpi/',
             'app/src/main/res/mipmap-xxhdpi/', 'app/src/main/res/mipmap-xxxhdpi/')
NEW_FILES = {
    'app/src/main/java/org/fcitx/fcitx5/android/data/RimePersonalData.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/core/RimeSwitches.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/group/RimeSwitchPreferences.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/core/RimeSwitchesTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/core/RimeSwitchOwnerTest.kt',
    '.github/actions/android-setup/action.yml',
    '.github/workflows/pre-release.yml',
    '.github/workflows/release.yml',
    '.github/workflows/release-publish.yml',
    '.github/workflows/release-prepare.yml',
    'tools/release.py',
    'tools/test_release.py',
    'tools/test_check_junit_results.py',
    'docs/RELEASING.zh-CN.md',
    'app/licenses/libraries/desugar_jdk_libs.json',
    'app/src/main/assets/bundled/themes/LIPiston.json',
    'app/src/main/java/org/fcitx/fcitx5/android/data/LinceBundleInstaller.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/LinceInputSettings.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/stats/UvvStatistics.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/theme/DefaultIcons.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/theme/IconSlotDefaults.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/theme/IconSlots.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/data/theme/LegacyThemeMigration.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/OneHandGeometry.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/candidates/CandidateTextSize.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/editing/TextEditingDefaults.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/panel/NativePanelDialog.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/panel/PanelActionRow.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/panel/PanelEditText.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/panel/PanelInputConnection.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/panel/PanelLayout.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/picker/PickerData.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/picker/PickerPageUi.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/picker/PickerPagesAdapter.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/picker/PickerPaginationUi.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/input/picker/PickerTabsUi.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/assistant/AssistantSettingsStore.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/assistant/SseLineReader.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/ui/main/LicenseNoticeViewer.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/ui/main/settings/behavior/LinceInputSettingsFragment.kt',
    'app/src/main/java/org/fcitx/fcitx5/android/utils/SecretCrypto.kt',
    'app/src/main/res/layout/panel_dropdown_item.xml',
    'app/src/main/res/layout/preference_about_header.xml',
    'app/src/main/res/layout/preference_settings_category_summary.xml',
    'app/src/main/res/mipmap-anydpi/ic_launcher.xml',
    'app/src/main/res/mipmap-anydpi/ic_launcher_debug.xml',
    'app/src/main/res/mipmap-anydpi/ic_launcher_round.xml',
    'app/src/main/res/mipmap-anydpi/ic_launcher_round_debug.xml',
    'app/src/main/res/values/license_notices.xml',
    'app/src/main/res/values/lince_input_settings.xml',
    'app/src/main/res/values/one_hand.xml',
    'app/src/main/res/values/panel.xml',
    'app/src/test/java/org/fcitx/fcitx5/android/data/LinceBundleInstallerTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/data/LinceInputSettingsTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/data/stats/UvvStatisticsTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/input/OneHandGeometryTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/input/action/RetiredMacroTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/input/keyboard/LinceKeyboardRegressionTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/input/picker/PickerPagesTest.kt',
    'app/src/test/java/org/fcitx/fcitx5/android/ui/main/LicensesFragmentTest.kt',
    'docs/CREDITS.zh-CN.md',
    'docs/DOCUMENTATION.zh-CN.md',
    'docs/RULES.zh-CN.md',
    'docs/assistants/layout/SKILL.md',
    'docs/assistants/layout/examples/00-minimal.json',
    'docs/assistants/layout/examples/01-qwerty.json',
    'docs/assistants/layout/examples/02-layers-split.json',
    'docs/assistants/layout/examples/03-key-features.json',
    'docs/assistants/layout/examples/04-editing-grid.json',
    'docs/assistants/layout/references/actions.md',
    'docs/assistants/layout/references/configuration.md',
    'docs/assistants/layout/references/format.md',
    'docs/assistants/layout/references/keys.md',
    'docs/assistants/layout/references/sources.md',
    'docs/assistants/layout/references/special-layouts.md',
    'docs/assistants/layout/references/troubleshooting.md',
    'docs/assistants/layout/references/verification.md',
    'docs/assistants/layout/skill-manifest.json',
    'docs/assistants/layout/system.md',
    'docs/branding/NOTICE.md',
    'docs/development/DESIGN.md',
    'docs/native/README.md',
    'docs/notices/clearurls/NOTICE.md',
    'docs/notices/material-icons/CC-BY-4.0.txt',
    'docs/notices/material-icons/NOTICE.md',
    'docs/notices/ndk/NOTICE-LLVM-NDK-28.0.13004108.txt',
    'docs/notices/ndk/NOTICE.md',
    'docs/LICENSE_AUDIT.zh-CN.md',
    'docs/testing/BUNDLED_FIXTURES.md',
    'docs/testing/MANUAL_TEST.zh-CN.md',
    'docs/tools/candidate-perf/README.md',
    'docs/tools/foxy-perf/README.md',
    'docs/tools/input-perf/P4_PROTOCOL.md',
    'docs/tools/input-perf/P4_README.md',
    'docs/tools/screen-perf/README.md',
    'docs/tools/settings-ui-palettes/README.md',
    'docs/tools/stroke-data/NOTICE.md',
    'docs/tools/stroke-data/VALIDATION.md',
    'rime/bundle-policy.json',
}


def paths(cwd, *args):
    return subprocess.check_output(['git', '-C', str(cwd), 'ls-files', '-z', *args]).decode().split('\0')[:-1]


def allowed(path):
    p = Path(path)
    return safe(path) and not any(x in ('.git', '.gradle', '.cxx', '__pycache__', 'build') for x in p.parts) and not (
        p.name in ('local.properties', 'gradle.properties.local', '.env') or
        p.suffix.lower() in ('.jks', '.keystore', '.ks', '.pem', '.key', '.apk', '.aar', '.log', '.pyc'))


def create(output):
    provenance(True)
    resource_selection = check_snapshot()
    contents = {}
    submodules = {}
    excluded = set(json.loads((ROOT / 'rime/bundle-policy.json').read_bytes())['excludedFiles'])
    for entry in git('ls-files', '--stage').splitlines():
        mode, commit, rest = entry.split(' ', 2)
        path = rest.split('\t', 1)[1]
        if mode != '160000':
            continue
        source = ROOT / path
        if git('rev-parse', 'HEAD', cwd=source) != commit or git('status', '--porcelain', '--untracked-files=all', cwd=source):
            raise ValueError('Source archive requires clean, fixed submodule: ' + path)
        submodules[path] = dict(commit=commit, files={}, omittedFiles={})
        for relative in paths(source):
            file = source / relative
            if file.is_symlink() or not file.is_file():
                raise ValueError('Unsupported submodule source: ' + str(file))
            if path == 'rime/rime-lince' and relative in excluded:
                submodules[path]['omittedFiles'][relative] = dict(sha256=sha(file.read_bytes()), size=file.stat().st_size,
                    reason='Excluded from Android distribution by rime/bundle-policy.json')
                continue
            target = path + '/' + relative
            contents[target] = file.read_bytes()
            submodules[path]['files'][relative] = sha(contents[target])
    candidates = set(paths(ROOT, '--cached'))
    for path in git('diff', '--name-only').splitlines():
        if path in NEW_FILES or path.startswith(NEW_ROOTS) or path.startswith('app/src/main/res/mipmap-anydpi/'):
            candidates.add(path)
    for path in paths(ROOT, '--others', '--exclude-standard'):
        if path in NEW_FILES or path.startswith(NEW_ROOTS) or path.startswith('app/src/main/res/mipmap-anydpi/'):
            candidates.add(path)
    for path in sorted(candidates):
        file = ROOT / path
        if path in submodules or not file.exists():
            continue
        if not allowed(path):
            raise ValueError('Refusing unexpected local/secret/generated source: ' + path)
        if file.is_symlink() and (not file.resolve().is_relative_to(ROOT) or not allowed(file.resolve().relative_to(ROOT).as_posix())):
            raise ValueError('Source symlink escapes reviewed repository inputs: ' + path)
        # Existing wrapper/play aliases are materialized as regular files so the
        # archive builds on platforms without symlink support.
        contents[path] = file.read_bytes()
    manifest = dict(formatVersion=1, androidHead=git('rev-parse', 'HEAD'), resourceSelection=resource_selection,
        androidDirty=bool(git('status', '--porcelain')), submodules=submodules,
        scope='Android working tree plus expanded submodules, omitting policy-excluded dictionary data listed in omittedFiles; SDK and Maven sources are separate materials',
        files={path: dict(sha256=sha(content), size=len(content),
                         mode=0o755 if os.access(ROOT / path, os.X_OK) else 0o644)
               for path, content in sorted(contents.items())})
    contents[MARKER] = encoded(manifest)
    output.parent.mkdir(parents=True, exist_ok=True)
    # No timestamps, host paths or uid/gid in the archive.
    with output.open('wb') as raw, gzip.GzipFile(fileobj=raw, mode='wb', filename='', mtime=0) as compressed:
        with tarfile.open(fileobj=compressed, mode='w|', format=tarfile.PAX_FORMAT) as archive:
            for path, content in sorted(contents.items()):
                info = tarfile.TarInfo('rime-lince-android/' + path)
                info.size = len(content)
                info.mode = manifest['files'].get(path, {}).get('mode', 0o644)
                archive.addfile(info, io.BytesIO(content))
    print(f'{output}: {output.stat().st_size} bytes; SHA-256 {sha(output.read_bytes())}')


def verify(root):
    manifest = json.loads((root / MARKER).read_bytes())
    # Importing this verifier can create Python bytecode beside the copied
    # sources. Ignore only those interpreter artifacts; all reviewed source
    # paths remain exact and extra regular files still fail the inventory check.
    current = {
        p.relative_to(root).as_posix()
        for p in root.rglob('*')
        if p.is_file() and p.name != MARKER and '__pycache__' not in p.parts and p.suffix != '.pyc'
    }
    if current != set(manifest['files']):
        raise ValueError('Source archive inventory mismatch')
    for path, record in manifest['files'].items():
        file = root / path
        expanded = any(path.startswith(prefix + '/') and path[len(prefix) + 1:] in source['files']
                       for prefix, source in manifest['submodules'].items())
        if not safe(path) or not (allowed(path) or expanded) or file.is_symlink() or not file.is_file() or sha(file.read_bytes()) != record['sha256']:
            raise ValueError('Source archive changed/missing: ' + path)
    print(f'Verified {len(manifest["files"])} source files; Android base {manifest["androidHead"]}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    commands.add_parser('create').add_argument('output', type=Path)
    commands.add_parser('verify').add_argument('root', type=Path, nargs='?', default=ROOT)
    args = parser.parse_args()
    if args.command == 'create':
        create(args.output.resolve())
    else:
        verify(args.root.resolve())
