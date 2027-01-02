# SPDX-License-Identifier: LGPL-2.1-or-later
"""Archive-content regressions and opt-in checks using the actual downloaded inputs."""
import copy
import io
import json
import os
from pathlib import Path
import tarfile
import tempfile
import subprocess
import unittest
from unittest.mock import patch
import zipfile

import release
import source_delivery as delivery


def encoded(value):
    return (json.dumps(value, sort_keys=True) + '\n').encode()


def zip_bytes(files):
    output = io.BytesIO()
    with zipfile.ZipFile(output, 'w') as archive:
        for name, data in files.items():
            archive.writestr(name, data)
    return output.getvalue()


def tar_bytes(files, root='source'):
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode='w:gz') as archive:
        for name, data in files.items():
            entry = tarfile.TarInfo(root + '/' + name)
            entry.size = len(data)
            archive.addfile(entry, io.BytesIO(data))
    return output.getvalue()


def source_fixture(directory, commit):
    """Small real archive structures with isolated synthetic trust roots; no gate is mocked."""
    sdk_commit = 'c' * 40
    core_files = {'downstream/android/sources.lock.json': b'{"sources":{}}\n'}
    core = tar_bytes(core_files)
    source_manifest = encoded(dict(librime_commit=sdk_commit, sources={},
        sources_lock_sha256=delivery.sha(core_files['downstream/android/sources.lock.json'])))
    sdk = encoded(dict(librime_commit=sdk_commit,
        sources_lock_sha256=json.loads(source_manifest)['sources_lock_sha256'],
        files={'licenses/example-LICENSE': delivery.sha(b'license')}))
    pin = dict(commit=sdk_commit, archiveSha256='9' * 64, coreSourceSha256=delivery.sha(core),
        manifestSha256=delivery.sha(sdk),
        sourceManifestSha256={abi: delivery.sha(source_manifest) for abi in release.ABI_IDS})
    lock = encoded(dict(repository='example/librime', librime_commit=sdk_commit,
                        abis=list(release.ABI_IDS), sha256=pin['archiveSha256']))
    native_files = {'librime.tar.gz': core, 'android-sdk.lock.json': lock,
                    'sdk-source-manifest.json': source_manifest, 'prepared-sdk-manifest.json': sdk,
                    'sdk-licenses/example-LICENSE': b'license', 'REBUILD.md': release.rebuild_guide(json.loads(lock)).encode(),
                    'REBUILD_NATIVE.py': (release.ROOT / 'tools/lince/rebuild_native.py').read_bytes()}
    native_files.update({'sdk-source-manifests/' + abi + '.json': source_manifest for abi in release.ABI_IDS})
    native_manifest = dict(formatVersion=2, sdkCommit=sdk_commit,
        sdkLockSha256=delivery.sha(lock), sourceManifestSha256=delivery.sha(source_manifest),
        rebuildGuide='REBUILD.md', rebuildGuideSha256=delivery.sha(native_files['REBUILD.md']),
        rebuildScript='REBUILD_NATIVE.py', rebuildScriptSha256=delivery.sha(native_files['REBUILD_NATIVE.py']),
        archives=[dict(component='librime-and-downstream-build', file='librime.tar.gz',
            sha256=delivery.sha(core), url=f'https://codeload.github.com/example/librime/tar.gz/{sdk_commit}')])
    native_files['SOURCE_MATERIALS.json'] = encoded(native_manifest)
    native_files['SHA256SUMS'] = ''.join(f'{delivery.sha(data)}  {name}\n'
        for name, data in sorted(native_files.items())).encode()
    (directory / 'native-sources.tar.gz').write_bytes(tar_bytes(native_files))
    maven_files = {'binaries/example-1.jar': zip_bytes({'Example.class': b'compiled example'}),
                   'example-1-sources.jar': zip_bytes({'Example.java': b'class Example {}'}),
                   'example-1.pom': b'<project><groupId>test</groupId><artifactId>example</artifactId><version>1</version></project>',
                   'licenses/MPL-2.0.txt': (release.ROOT / 'docs/notices/spdx/MPL-2.0.txt').read_bytes(),
                   'tools/source_delivery.py': Path(delivery.__file__).read_bytes()}
    def item(name):
        return dict(file=name, sha256=delivery.sha(maven_files[name]))
    maven_manifest = dict(formatVersion=2, androidCommit=commit, components=[dict(
        coordinate='test:example:1', binaries=[item('binaries/example-1.jar')],
        sources=[item('example-1-sources.jar')], pom=item('example-1.pom'))],
        supplementalFiles=[item('licenses/MPL-2.0.txt'), item('tools/source_delivery.py')])
    maven_files['manifest.json'] = encoded(maven_manifest)
    (directory / 'maven-sources.tar.gz').write_bytes(tar_bytes(maven_files))
    resource_source = b'resource source\n'
    resource_license = b'example resource license\n'
    tree = {name: dict(mode='100644', kind='blob', object=release.blob_id(data))
            for name, data in {'resource.txt': resource_source, 'LICENSE': resource_license}.items()}
    raw_commit = ('tree ' + release.git_tree_id(tree) + '\nauthor Test <test@example.invalid> 0 +0000\n'
                  'committer Test <test@example.invalid> 0 +0000\n\nResource fixture\n').encode()
    resource_commit = release.git_object_id('commit', raw_commit)
    selected = dict(commit=resource_commit, baseEpoch=8, resourceEpoch=8000002)
    android_files = {'native/rime-sdk.lock.json': lock,
                     'rime/bundle-policy.json': encoded(dict(excludedFiles=[], resourceEpoch=8000002)),
                     'rime/rime-lince/resource.txt': resource_source,
                     'rime/rime-lince/LICENSE': resource_license}
    tracked = {name: ['100644', 'blob', release.blob_id(data)] for name, data in android_files.items()
               if not name.startswith('rime/rime-lince/')}
    tracked['rime/rime-lince'] = ['160000', 'commit', resource_commit]
    marker = dict(androidHead=commit, resourceSelection=selected, androidDirty=True,
        files={name: dict(sha256=delivery.sha(data), size=len(data)) for name, data in android_files.items()},
        submodules={'rime/rime-lince': dict(commit=resource_commit, gitCommit=raw_commit.decode(),
            gitFiles=tree, files={'resource.txt': delivery.sha(resource_source), 'LICENSE': delivery.sha(resource_license)}, omittedFiles={})})
    android_files['SOURCE_ARCHIVE.json'] = encoded(marker)
    (directory / 'android-sources.tar.gz').write_bytes(tar_bytes(android_files))
    coverage = release.source_coverage(commit, selected,
        release.digest(directory / 'android-sources.tar.gz'), release.digest(directory / 'native-sources.tar.gz'),
        release.digest(directory / 'maven-sources.tar.gz'), delivery.sha(android_files['SOURCE_ARCHIVE.json']),
        delivery.sha(native_files['SOURCE_MATERIALS.json']), maven_manifest, maven_files['manifest.json'], native_manifest)
    release.write(directory / 'source-coverage.json', coverage)
    return dict(pin=pin, tracked=tracked, selected=selected, sdk=sdk, sdk_sources=source_manifest,
                maven=maven_manifest, maven_files=maven_files, native_files=native_files,
                android_files=android_files)


class SdkProvenanceTest(unittest.TestCase):
    def test_trusted_sdk_pin_matches_current_lock(self):
        lock = json.loads((delivery.ROOT / 'native/rime-sdk.lock.json').read_bytes())
        self.assertEqual(delivery.SDK_PROVENANCE['commit'], lock['librime_commit'])
        self.assertEqual(delivery.SDK_PROVENANCE['archiveSha256'], lock['sha256'])
        self.assertEqual(set(delivery.SDK_PROVENANCE['sourceManifestSha256']), set(lock['abis']))


class ArchiveValidationTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        # Synthetic fixtures exercise all validators with their own trusted pins.
        self.addCleanup(patch.stopall)
        patch.object(delivery, 'UPSTREAM', {}).start()
        self.data = source_fixture(self.root, 'a' * 40)
        patch.object(delivery, 'SDK_PROVENANCE', self.data['pin']).start()
        patch.object(release, 'tracked_source_records', return_value=self.data['tracked']).start()

    def test_valid_content_archives(self):
        marker, _, lock = release.verify_android_sources(self.root / 'android-sources.tar.gz',
                                                        'a' * 40, self.data['selected'])
        release.verify_native_sources(self.root / 'native-sources.tar.gz', lock)
        manifest, _ = delivery.verify_tar(self.root / 'maven-sources.tar.gz')
        self.assertEqual(manifest['components'][0]['coordinate'], 'test:example:1')

    def test_source_missing_changed_version_hash_or_unlisted_is_rejected(self):
        for failure in ('missing', 'version', 'hash', 'empty-code', 'extra'):
            with self.subTest(failure=failure):
                files = copy.deepcopy(self.data['maven_files'])
                manifest = json.loads(files['manifest.json'])
                if failure == 'missing':
                    del files['example-1-sources.jar']
                elif failure == 'version':
                    manifest['components'][0]['coordinate'] = 'test:example:2'
                elif failure == 'hash':
                    files['example-1-sources.jar'] += b'tampered'
                elif failure == 'empty-code':
                    files['example-1-sources.jar'] = zip_bytes({'LICENSE': b'license'})
                    manifest['components'][0]['sources'][0]['sha256'] = delivery.sha(files['example-1-sources.jar'])
                else:
                    files['unlisted'] = b'extra'
                files['manifest.json'] = encoded(manifest)
                path = self.root / 'bad.tar.gz'
                path.write_bytes(tar_bytes(files))
                with self.assertRaises(ValueError):
                    delivery.verify_tar(path)

    def test_native_self_reported_checksums_cannot_hide_changed_core_or_license(self):
        for name in ('librime.tar.gz', 'sdk-licenses/example-LICENSE', 'sdk-source-manifests/x86.json', 'REBUILD_NATIVE.py', 'sdk-source-manifest.json', 'REBUILD.md'):
            with self.subTest(name=name):
                files = copy.deepcopy(self.data['native_files'])
                files[name] += b'tampered'
                materials = json.loads(files['SOURCE_MATERIALS.json'])
                if name == 'librime.tar.gz':
                    materials['archives'][0]['sha256'] = delivery.sha(files[name])
                if name == 'REBUILD_NATIVE.py':
                    materials['rebuildScriptSha256'] = delivery.sha(files[name])
                if name == 'REBUILD.md':
                    materials['rebuildGuideSha256'] = delivery.sha(files[name])
                if name == 'sdk-source-manifest.json':
                    materials['sourceManifestSha256'] = delivery.sha(files[name])
                files['SOURCE_MATERIALS.json'] = encoded(materials)
                files['SHA256SUMS'] = ''.join(f'{delivery.sha(data)}  {path}\n' for path, data in
                    sorted(files.items()) if path != 'SHA256SUMS').encode()
                path = self.root / 'bad.tar.gz'
                path.write_bytes(tar_bytes(files))
                with self.assertRaises(ValueError):
                    release.verify_native_sources(path, self.data['android_files']['native/rime-sdk.lock.json'])

    def test_recipient_preparation_allows_modified_debug_resources_and_keeps_release_gate(self):
        import sys
        sys.path.insert(0, str(release.ROOT / 'tools/lince'))
        import rebuild_android
        import bundle
        import update_source
        extracted = self.root / 'extracted'
        for name, data in self.data['android_files'].items():
            target = extracted / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        original = (extracted / 'SOURCE_ARCHIVE.json').read_bytes()
        record = rebuild_android.prepare(extracted)
        self.assertEqual(record['originalSourceManifestSha256'], delivery.sha(original))
        self.assertNotEqual(record['recipientSubmoduleCommits']['rime/rime-lince'], self.data['selected']['commit'])
        (extracted / 'rime/rime-lince/resource.txt').write_text('recipient modification')
        def git(*args, cwd=extracted):
            return subprocess.check_output(['git', '-C', str(cwd), *args], text=True).strip()
        with patch.object(bundle, 'ROOT', extracted), patch.object(bundle, 'git', side_effect=git), patch.object(update_source, 'ROOT', extracted):
            self.assertTrue(bundle.provenance(False)[2])
            self.assertEqual(update_source.build_policy(json.loads((extracted / 'rime/bundle-policy.json').read_bytes()))['resourceEpoch'], 8000000)
            with self.assertRaisesRegex(ValueError, 'dirty'):
                bundle.provenance(True)
        with self.assertRaises(ValueError):
            rebuild_android.prepare(extracted)

    def test_wrong_android_commit_and_self_consistent_changed_source_are_rejected(self):
        with self.assertRaises(ValueError):
            release.verify_android_sources(self.root / 'android-sources.tar.gz', 'b' * 40, self.data['selected'])
        files = copy.deepcopy(self.data['android_files'])
        path = 'rime/rime-lince/resource.txt'
        files[path] = b'changed'
        marker = json.loads(files['SOURCE_ARCHIVE.json'])
        marker['files'][path] = dict(sha256=delivery.sha(files[path]), size=len(files[path]))
        files['SOURCE_ARCHIVE.json'] = encoded(marker)
        bad = self.root / 'bad.tar.gz'
        bad.write_bytes(tar_bytes(files))
        with self.assertRaisesRegex(ValueError, 'Git object'):
            release.verify_android_sources(bad, 'a' * 40, self.data['selected'])


@unittest.skipUnless(os.environ.get('SOURCE_DELIVERY_REAL_ROOT'), 'requires separately collected public source inputs')
class RealInputTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(os.environ['SOURCE_DELIVERY_REAL_ROOT'])

    def test_desugar_and_psl_real_upstream_binary_and_source(self):
        root = self.root / 'maven-all-real'
        components = delivery.component_map(delivery.read_manifest(root))
        for coordinate in (delivery.DESUGAR_COORDINATE, delivery.CONFIG_COORDINATE,
                           delivery.PSL_COORDINATE):
            delivery.verify_upstreams(root, components, lambda name: (root / name).read_bytes(), {coordinate})

    def test_real_complete_inventory_with_r8_sources(self):
        manifest = delivery.validate_tree(self.root / 'maven-all-real')
        component = delivery.component_map(manifest)[delivery.CONFIG_COORDINATE]
        forms = {form['kind']: form for form in component['sourceForms']}
        self.assertEqual(set(forms), {
            'configuration-resource', 'r8-source-archive',
            'r8-commit-configuration-archive', 'configuration-conversion-archive',
            'configuration-implementation-archive', 'r8-release-jar',
            'android-sdk-33', 'android-sdk-34'})
        record = delivery.UPSTREAM[delivery.CONFIG_COORDINATE]
        self.assertEqual(len(record['classSources']), 29)
        self.assertEqual(len(record['classSourceFiles']), 17)
        self.assertEqual(forms['r8-source-archive']['commit'], record['r8Commit'])

    def test_pinned_r8_sources_reject_changed_classes_sources_inputs_or_resources(self):
        root = self.root / 'maven-all-real'
        components = delivery.component_map(delivery.read_manifest(root))
        component = components[delivery.CONFIG_COORDINATE]
        record = delivery.UPSTREAM[delivery.CONFIG_COORDINATE]
        def get(name):
            return (root / name).read_bytes()
        source_data = get(record['r8SourceFile'])
        for mutation in ('member', 'class-source', 'source-manifest', 'source-content', 'input-pin'):
            with self.subTest(mutation=mutation):
                changed = copy.deepcopy(record)
                if mutation == 'member':
                    changed['r8SourceFiles']['LICENSE'] = '0' * 64
                elif mutation == 'class-source':
                    changed['classSourceFiles']['src/library_desugar/java/java/time/TimeConversions.java'] = '0' * 64
                elif mutation == 'source-manifest':
                    changed['libraryDesugarSourceManifestSha256'] = '0' * 64
                elif mutation == 'source-content':
                    changed['r8SourceContentSha256'] = '0' * 64
                else:
                    changed['r8InputPins']['third_party/android_jar/lib-v33.tar.gz.sha1'] = '0' * 40
                with self.assertRaises(ValueError):
                    delivery.check_r8_source_archive(source_data, changed)
        binary = get(next(item['file'] for item in component['binaries']))
        for mutation in ('resource', 'class', 'conversion', 'android', 'implementation', 'forms'):
            with self.subTest(mutation=mutation):
                changed = copy.deepcopy(record)
                changed_component = copy.deepcopy(component)
                if mutation == 'resource':
                    key = 'META-INF/desugar/d8/lint/compile_api_level_30/desugared_apis_30_1.txt'
                    changed['resources'][key] = '0' * 64
                elif mutation == 'class':
                    changed['classSources']['java/time/TimeConversions.class'] = ('0' * 64, changed['classSources']['java/time/TimeConversions.class'][1])
                elif mutation == 'conversion':
                    changed['conversionSha1'] = '0' * 40
                elif mutation == 'android':
                    changed['android34Sha1'] = '0' * 40
                elif mutation == 'implementation':
                    changed['implementationCommit'] = '0' * 40
                else:
                    changed_component['sourceForms'] = changed_component['sourceForms'][:-1]
                with self.assertRaises(ValueError):
                    delivery.verify_configuration(changed_component, binary, changed, get)
        with zipfile.ZipFile(io.BytesIO(binary)) as jar:
            entries = {name: jar.read(name) for name in jar.namelist() if not name.endswith('/')}
        entries['java/time/Extra.class'] = b'extra'
        with self.assertRaises(ValueError):
            delivery.verify_configuration(component, zip_bytes(entries), record, get)
        entries = {name: data for name, data in entries.items() if name != 'java/time/Extra.class'}
        entries['java/time/TimeConversions.class'] = b'changed'
        with self.assertRaises(ValueError):
            delivery.verify_configuration(component, zip_bytes(entries), record, get)

    def test_real_native_materials(self):
        materials, _ = release.verify_native_sources(self.root / 'native-real.tar.gz',
            (release.ROOT / 'native/rime-sdk.lock.json').read_bytes())
        self.assertEqual(len(materials['archives']), 11)

    def test_pinned_psl_rejects_changed_input_generator_binary_or_commit(self):
        root = self.root / 'maven-all-real'
        components = delivery.component_map(delivery.read_manifest(root))
        record = delivery.UPSTREAM[delivery.PSL_COORDINATE]
        for field in ('commit', 'sha256'):
            changed = copy.deepcopy(components)
            changed[delivery.PSL_COORDINATE]['sourceForms'][0][field] = '0' * (40 if field == 'commit' else 64)
            with self.subTest(field=field), self.assertRaises(ValueError):
                delivery.verify_upstreams(root, changed, lambda name: (root / name).read_bytes(), {delivery.PSL_COORDINATE})
        binary_path = components[delivery.PSL_COORDINATE]['binaries'][0]['file']
        with self.assertRaises(ValueError):
            delivery.verify_upstreams(root, components,
                lambda name: (root / name).read_bytes() + (b'changed' if name == binary_path else b''), {delivery.PSL_COORDINATE})
        keys = ('inputPath', 'generatorPath', 'generatedPath', 'noticePath')
        with tarfile.open(root / record['archiveFile']) as archive:
            values = {key: delivery.member_bytes(archive, record[key]) for key in keys}
        for key in keys:
            altered = {record[name]: data + (b'changed' if name == key else b'') for name, data in values.items()}
            with self.subTest(member=key), self.assertRaisesRegex(ValueError, 'member hash mismatch'):
                delivery.check_archive_members(tar_bytes(altered), record)
        source = values['inputPath']
        generated = values['generatedPath']
        import gzip
        self.assertNotEqual(delivery.psl_payload(source + b'\nexample.invalid\n'), gzip.decompress(generated))


if __name__ == '__main__':
    unittest.main()
