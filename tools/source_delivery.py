#!/usr/bin/env python3
# SPDX-License-Identifier: LGPL-2.1-or-later
"""Collect and validate exact Maven runtime binaries and their corresponding sources."""
import argparse
import hashlib
import gzip
import struct
import io
import json
import re
from pathlib import Path, PurePosixPath
import tarfile
import urllib.request
import zipfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]


# Verified against the cached official ZIP selected by native/rime-sdk.lock.json.
SDK_PROVENANCE = {
    'commit': 'a8159a3abe5242fa28daaf99a108322b5c2f966e',
    'archiveSha256': '77a9ad007f3a54b4d6d7eab773bb8bdc06cf0120225b5b204348397f5fc7d258',
    'coreSourceSha256': 'c9d44fbb678ce0204a1a4af57f39e6c68b14e2d738fc683bee371bcd792dff1f',
    'manifestSha256': '8b50bce0c44cac8245202742bdc7b89559402e1a5eb06e7bb45814fae7c6e5ba',
    'sourceManifestSha256': {
        'armeabi-v7a': 'af7d163c25ce73604af8a70f90bdb3db54eb862f44c8b40cd2108e97776995ff',
        'arm64-v8a': 'e8efbea8eec8ae65adad06b0a556b5a7081ad85df15d1602345c531686e577e2',
        'x86': 'ff23c342b4239685a0ed61292846ec761f9b157b6f3cd7d7b001123c5231726f',
        'x86_64': 'd756c81640151724b1e0aa8f58315c043c744d84e87257738352ab14bc8dc107',
    },
}


UPSTREAM = {
    'com.android.tools:desugar_jdk_libs:2.1.5': {
        'kind': 'upstream-source-archive',
        'commit': '73170c345e6a762fc6a1f0301bb15218850023ef',
        'url': 'https://codeload.github.com/google/desugar_jdk_libs/tar.gz/73170c345e6a762fc6a1f0301bb15218850023ef',
        'archiveSha256': '4cd2faa88ecb2450522fd4f0dcd11d6df878d7197b2276fb35532c50267f7a64',
        'binarySha256': 'd8044befae095781b9a80bf1faa92edc30382d75d437476784c1bf991598a976',
        'versionPath': 'VERSION_JDK11.txt',
        'versionText': '# Version for releasing JDK 11 based Maven artifact.\n2.1.5\n',
        'licenseHashes': {
            'LICENSE': '4b9abebc4338048a7c2dc184e9f800deb349366bdf28eb23c2677a77b4c87726',
            'ADDITIONAL_LICENSE_INFO': 'a69bce275ba7a3570af6579cb0f55682cd75fedfcd49e0e8e9022270c447c916',
            'ASSEMBLY_EXCEPTION': 'a44eb7b5caf5534c6ef536b21edb40b4d6babf91bf97d9d45596868618b2c6fb',
        },
        'archiveFile': 'upstream/desugar_jdk_libs-73170c345e6a762fc6a1f0301bb15218850023ef.tar.gz',
        'pomUrl': 'https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs/2.1.5/desugar_jdk_libs-2.1.5.pom',
        'pomSha256': '2e195880f15d4545c8d60b2d2cac52201ccf98db7a29db2577ad5826a930fcca',
        'pomLicense': 'GNU General Public License, version 2, with the Classpath Exception',
    },
    'com.android.tools:desugar_jdk_libs_configuration:2.1.5': {
        'kind': 'configuration-resource',
        'binarySha256': '7bc9051b3a1ec19806311dcb6aa9b9ba7ef9c22caa6f4810da55bde285fb7770',
        'resourcePath': 'META-INF/desugar/d8/desugar.json',
        'resourceSha256': 'b7710e2d17b8a93c7d95fd4754a305b98e3d1e93ccfedc3f2445f17303e80290',
        'license': 'BSD-3-Clause',
        'file': 'configuration/META-INF/desugar/d8/desugar.json',
        'pomUrl': 'https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs_configuration/2.1.5/desugar_jdk_libs_configuration-2.1.5.pom',
        'pomSha256': 'b2099735b93905d6f01b52e136d1364280cd6a72c6e7ea3be274a6c67703f2b4',
        'pomLicense': 'BSD-3-Clause',
    },
    'com.squareup.okhttp3:okhttp:4.12.0': {
        'kind': 'upstream-source-archive-with-generated-resource-check',
        'commit': '4984568367caaf359b82c452bd28b5e192824d1c',
        'url': 'https://codeload.github.com/square/okhttp/tar.gz/4984568367caaf359b82c452bd28b5e192824d1c',
        'archiveSha256': '47f24864600a6e601b76a4e051cbc32f0b976ed537173ac36f9eda8ce88f726f',
        'binarySha256': 'b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0',
        'inputPath': 'okhttp/src/test/resources/okhttp3/internal/publicsuffix/public_suffix_list.dat',
        'inputSha256': 'e8b273972eb5a70e888bd3e7d7c5b9b04e600a59d69def9136a74d70ae6fcdd3',
        'generatorPath': 'okhttp/src/test/java/okhttp3/internal/publicsuffix/PublicSuffixListGenerator.java',
        'generatorSha256': 'f2017cf7d4479b591529ba39cc8b08b2d92928cfc93add6589b326cb33dd2719',
        'generatedPath': 'okhttp/src/main/resources/okhttp3/internal/publicsuffix/publicsuffixes.gz',
        'generatedSha256': '9af43e9995ec749e7a30eec4e5a87770d7e2027847084a07cca82060eff0c791',
        'noticePath': 'okhttp/src/main/resources/okhttp3/internal/publicsuffix/NOTICE',
        'noticeSha256': '8a9c58fbded5ea3474315e4a9824ca8b1486098a1a03e897e0b19419d5e1876a',
        'archiveFile': 'upstream/okhttp-4984568367caaf359b82c452bd28b5e192824d1c.tar.gz',
        'pomUrl': 'https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.pom',
        'pomSha256': '7c737040a9419522e7c50cc027416a70fe7c7629e52b219935ade6b4119c7d38',
        'pomLicense': 'The Apache Software License, Version 2.0',
    },
}
PSL_COORDINATE = 'com.squareup.okhttp3:okhttp:4.12.0'
DESUGAR_COORDINATE = 'com.android.tools:desugar_jdk_libs:2.1.5'
CONFIG_COORDINATE = 'com.android.tools:desugar_jdk_libs_configuration:2.1.5'


def sha(data):
    return hashlib.sha256(data).hexdigest()


def digest_file(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def safe_path(value):
    if not isinstance(value, str):
        raise ValueError('Invalid source inventory path')
    path = PurePosixPath(value)
    if path.is_absolute() or not path.parts or any(part in ('', '.', '..') for part in path.parts):
        raise ValueError('Unsafe source inventory path: ' + value)
    return path.as_posix()


def member_bytes(archive, suffix):
    matches = [item for item in archive.getmembers()
               if item.isfile() and (item.name == suffix or item.name.endswith('/' + suffix))]
    if len(matches) != 1:
        raise ValueError('Expected one upstream source member: ' + suffix)
    return archive.extractfile(matches[0]).read()


def check_archive_members(data, record):
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
        if record['kind'] == 'upstream-source-archive':
            version = member_bytes(archive, record['versionPath'])
            if version.decode('utf-8') != record['versionText']:
                raise ValueError('desugar_jdk_libs source archive has the wrong Maven version')
            for name, expected in record['licenseHashes'].items():
                if sha(member_bytes(archive, name)) != expected:
                    raise ValueError('desugar_jdk_libs upstream license hash mismatch: ' + name)
            member_bytes(archive, 'tools/build_maven_artifact.py')
            member_bytes(archive, f"desugar_jdk_libs-{record['commit']}/BUILD")
            member_bytes(archive, 'jdk11/src/BUILD')
        elif record['kind'] == 'upstream-source-archive-with-generated-resource-check':
            values = {}
            for key in ('inputPath', 'generatorPath', 'generatedPath', 'noticePath'):
                values[key] = member_bytes(archive, record[key])
            for key, digest_key in (('inputPath', 'inputSha256'), ('generatorPath', 'generatorSha256'),
                                    ('generatedPath', 'generatedSha256'), ('noticePath', 'noticeSha256')):
                if sha(values[key]) != record[digest_key]:
                    raise ValueError('OkHttp PSL source member hash mismatch: ' + key)
            return values
        else:
            raise ValueError('Unexpected upstream source record kind')
    return None


def psl_payload(source):
    """Offline equivalent of the pinned OkHttp Java generator (unsigned UTF-8 sort)."""
    rules, exceptions = set(), set()
    for line in source.decode('utf-8').splitlines():
        if not line.strip() or line.startswith('//'):
            continue
        value = line.encode('utf-8')
        (exceptions if value.startswith(b'!') else rules).add(value[1:] if value.startswith(b'!') else value)
    normal = b''.join(rule + b'\n' for rule in sorted(rules))
    exception = b''.join(rule + b'\n' for rule in sorted(exceptions))
    return struct.pack('>I', len(normal)) + normal + struct.pack('>I', len(exception)) + exception


def read_manifest(directory):
    manifest = json.loads((directory / 'manifest.json').read_text(encoding='utf-8'))
    if manifest.get('formatVersion') not in (1, 2) or not isinstance(manifest.get('components'), list):
        raise ValueError('Invalid Maven source inventory')
    return manifest


def component_map(manifest):
    result = {}
    for component in manifest['components']:
        coordinate = component.get('coordinate')
        if not isinstance(coordinate, str) or len(coordinate.split(':')) != 3 or coordinate in result:
            raise ValueError('Invalid or duplicate Maven coordinate')
        result[coordinate] = component
    return result


def runtime_components(manifest):
    return [dict(coordinate=c['coordinate'], binaries=sorted([
        dict(file=PurePosixPath(item['file']).name, sha256=item['sha256'])
        for item in c['binaries']], key=lambda item: item['file']))
        for c in sorted(manifest['components'], key=lambda item: item['coordinate'])]


def check_file(directory, item, field='file'):
    path = safe_path(item.get(field))
    file = directory.joinpath(*PurePosixPath(path).parts)
    if not file.is_file() or file.is_symlink() or digest_file(file) != item.get('sha256'):
        raise ValueError('Missing or changed Maven source material: ' + path)
    return file


def has_classes(data):
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for name in archive.namelist():
            if name.endswith('.class'):
                return True
            if name.endswith('.jar') and has_classes(archive.read(name)):
                return True
    return False


def validate_manifest(manifest, get_file, actual):
    if manifest.get('formatVersion') != 2:
        raise ValueError('Maven source collection has not been finalized')
    if not isinstance(manifest.get('androidCommit'), str) or re.fullmatch('[a-f0-9]{40}', manifest['androidCommit']) is None:
        raise ValueError('Maven source inventory lacks the Android commit')
    components = component_map(manifest)
    for coordinate in UPSTREAM:
        if coordinate not in components:
            raise ValueError('Required Maven component missing: ' + coordinate)
    files = {'manifest.json'}
    def checked(item):
        relative = safe_path(item.get('file'))
        data = get_file(relative)
        if data is None or sha(data) != item.get('sha256'):
            raise ValueError('Maven source material missing/hash mismatch: ' + relative)
        files.add(relative)
        return data
    for coordinate, component in components.items():
        group, module, version = coordinate.split(':')
        binaries, sources = component.get('binaries'), component.get('sources')
        if not isinstance(binaries, list) or not binaries or not isinstance(sources, list):
            raise ValueError('Invalid component inventory: ' + coordinate)
        binary_data = [checked(item) for item in binaries]
        for item in sources:
            name = PurePosixPath(item['file']).name
            if name != module + '-' + version + '-sources.jar':
                raise ValueError('Maven source classifier/version mismatch: ' + coordinate)
            with zipfile.ZipFile(io.BytesIO(checked(item))) as archive:
                if archive.testzip() is not None:
                    raise ValueError('Corrupt Maven source JAR: ' + coordinate)
                if not any(n.endswith(('.java', '.kt', '.scala', '.groovy', '.kts')) for n in archive.namelist()):
                    # Recent AndroidX compatibility artifacts are deliberately code-free.
                    if any(has_classes(binary) for binary in binary_data):
                        raise ValueError('Maven source JAR lacks code for compiled binary: ' + coordinate)
        pom = component.get('pom')
        if not pom:
            raise ValueError('Maven component lacks its published POM: ' + coordinate)
        root = ET.fromstring(checked(pom))
        def text(name):
            return root.findtext('{*}' + name) or root.findtext('{*}parent/{*}' + name)
        if text('artifactId') != module or text('groupId') != group or text('version') != version:
            raise ValueError('Maven POM coordinate/version mismatch: ' + coordinate)
        for item in component.get('sourceForms', []):
            checked(item)
        if not sources and not component.get('sourceForms'):
            raise ValueError('Maven component has no corresponding source form: ' + coordinate)
    for item in manifest.get('supplementalFiles', []):
        checked(item)
    if actual != files:
        raise ValueError('Maven source archive has unlisted or missing files')
    mpl = get_file('licenses/MPL-2.0.txt')
    if mpl is None or sha(mpl) != '66a3107d5ad6a058aab753eaac2047ccb2ed0e39465dd0fe5844da3e300d5172':
        raise ValueError('Maven source archive lacks the original MPL-2.0 text')
    if get_file('tools/source_delivery.py') != Path(__file__).read_bytes():
        raise ValueError('Maven source archive lacks the matching offline PSL converter/verifier')
    verify_upstreams(None, components, get_file)
    return manifest


def validate_tree(directory):
    manifest = read_manifest(directory)
    paths = list(directory.rglob('*'))
    if any(p.is_symlink() for p in paths):
        raise ValueError('Maven source tree contains symlinks')
    actual = {path.relative_to(directory).as_posix() for path in paths if path.is_file()}
    def get_file(name):
        file = directory.joinpath(*PurePosixPath(safe_path(name)).parts)
        return file.read_bytes() if file.is_file() else None
    return validate_manifest(manifest, get_file, actual)


def verify_upstreams(directory, components, get_file, only_coordinates=None):
    for coordinate, record in UPSTREAM.items():
        if only_coordinates is not None and coordinate not in only_coordinates:
            continue
        component = components[coordinate]
        binaries = component['binaries']
        expected_binary_hash = record['binarySha256']
        matches = [item for item in binaries if item.get('sha256') == expected_binary_hash]
        if len(matches) != 1:
            raise ValueError('Pinned Maven binary/version mismatch: ' + coordinate)
        binary = get_file(matches[0]['file'])
        if sha(binary) != expected_binary_hash:
            raise ValueError('Maven binary bytes differ from their inventory: ' + coordinate)
        if coordinate == CONFIG_COORDINATE:
            with zipfile.ZipFile(io.BytesIO(binary)) as jar:
                config = jar.read(record['resourcePath'])
                extra = sorted(name for name in jar.namelist() if name.endswith('.class'))
            if sha(config) != record['resourceSha256']:
                raise ValueError('Desugar configuration resource differs from pinned source form')
            config_record = component.get('sourceForms', [{}])[0]
            if (config_record.get('kind') != 'configuration-resource' or
                    get_file(config_record.get('file', '')) != config):
                raise ValueError('Desugar configuration source form is not the exact JAR resource')
            if extra:
                raise ValueError('SOURCE DELIVERY BLOCKED: desugar_jdk_libs_configuration:2.1.5 '
                                 'contains compiled R8 conversion/wrapper classes; exact R8 revision, '
                                 'class sources and configuration generation inputs are not yet verified')
            raise ValueError('SOURCE DELIVERY BLOCKED: desugar configuration generation inputs are not verified')
        elif coordinate in (DESUGAR_COORDINATE, PSL_COORDINATE):
            forms = component.get('sourceForms', [])
            source_forms = [item for item in forms if item.get('kind') == record['kind']]
            if len(source_forms) != 1:
                raise ValueError('Missing pinned upstream source archive: ' + coordinate)
            form = source_forms[0]
            if form.get('commit') != record['commit'] or form.get('sha256') != record['archiveSha256']:
                raise ValueError('Pinned upstream source identity mismatch: ' + coordinate)
            data = get_file(form['file'])
            if sha(data) != record['archiveSha256']:
                raise ValueError('Pinned upstream source archive changed: ' + coordinate)
            values = check_archive_members(data, record)
            if coordinate == PSL_COORDINATE:
                with zipfile.ZipFile(io.BytesIO(binary)) as jar:
                    generated = jar.read('okhttp3/internal/publicsuffix/publicsuffixes.gz')
                    notice = jar.read('okhttp3/internal/publicsuffix/NOTICE')
                if gzip.decompress(generated) != psl_payload(values['inputPath']):
                    raise ValueError('OkHttp PSL text does not reproduce the generated payload')
                if generated != values['generatedPath'] or notice != values['noticePath']:
                    raise ValueError('OkHttp JAR PSL resource/NOTICE differ from the pinned source archive')
        else:
            raise ValueError('Unexpected required source component: ' + coordinate)
        pom = component.get('pom')
        if not pom or pom.get('license') != record['pomLicense']:
            raise ValueError('Pinned component POM is missing: ' + coordinate)
        pom_bytes = get_file(pom['file'])
        if sha(pom_bytes) != record['pomSha256'] or pom.get('sha256') != record['pomSha256']:
            raise ValueError('Pinned component POM hash mismatch: ' + coordinate)
        try:
            licenses = [item.text.strip() for item in ET.fromstring(pom_bytes).findall('.//{*}licenses/{*}license/{*}name')
                        if item.text]
        except ET.ParseError as error:
            raise ValueError('Invalid component POM: ' + coordinate) from error
        if record['pomLicense'] not in licenses:
            raise ValueError('Pinned component POM license mismatch: ' + coordinate)


def verify_tar(path):
    with tarfile.open(path, 'r:gz') as archive:
        members = {}
        root_names = set()
        for member in archive.getmembers():
            p = PurePosixPath(member.name)
            if p.is_absolute() or any(part in ('', '.', '..') for part in p.parts):
                raise ValueError('Unsafe path in Maven source archive')
            if member.issym() or member.islnk() or not (member.isfile() or member.isdir()):
                raise ValueError('Unsupported entry in Maven source archive')
            if member.isfile():
                if p.as_posix() in members:
                    raise ValueError('Duplicate file in Maven source archive: ' + p.as_posix())
                members[p.as_posix()] = archive.extractfile(member).read()
                root_names.add(p.parts[0])
        if len(root_names) != 1:
            raise ValueError('Maven source archive must contain exactly one root directory')
        prefix = next(iter(root_names)) + '/'
        if prefix + 'manifest.json' not in members:
            raise ValueError('Maven source archive is missing manifest.json')
        manifest = json.loads(members[prefix + 'manifest.json'])
        if manifest.get('formatVersion') != 2 or not isinstance(manifest.get('components'), list):
            raise ValueError('Invalid Maven source archive manifest')
        actual = {name[len(prefix):] for name in members if name.startswith(prefix)}
        get_file = lambda name: members.get(prefix + safe_path(name))
        validate_manifest(manifest, get_file, actual)
        return manifest, members[prefix + 'manifest.json']


def download(url, target, expected):
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and digest_file(target) == expected:
        return
    temporary = target.with_suffix(target.suffix + '.part')
    request = urllib.request.Request(url, headers={'User-Agent': 'rime-lince-source-delivery/1'})
    with urllib.request.urlopen(request, timeout=120) as response, temporary.open('wb') as output:
        while True:
            block = response.read(1024 * 1024)
            if not block:
                break
            output.write(block)
    if digest_file(temporary) != expected:
        temporary.unlink(missing_ok=True)
        raise ValueError('Upstream source archive hash mismatch: ' + url)
    temporary.replace(target)


def collect(directory):
    manifest = read_manifest(directory)
    components = component_map(manifest)
    for coordinate, record in UPSTREAM.items():
        component = components.get(coordinate)
        if component is None:
            raise ValueError('Required Maven component missing: ' + coordinate)
        binaries = component.get('binaries', [])
        if sum(item.get('sha256') == record['binarySha256'] for item in binaries) != 1:
            raise ValueError('Pinned Maven binary/version mismatch: ' + coordinate)
        if coordinate == CONFIG_COORDINATE:
            binary = check_file(directory, next(item for item in binaries
                                                if item.get('sha256') == record['binarySha256'])).read_bytes()
            with zipfile.ZipFile(io.BytesIO(binary)) as jar:
                config = jar.read(record['resourcePath'])
            if sha(config) != record['resourceSha256']:
                raise ValueError('Desugar configuration resource hash mismatch')
            target = directory / record['file']
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(config)
            component['sourceForms'] = [dict(kind=record['kind'], file=record['file'], sha256=sha(config),
                binarySha256=record['binarySha256'], resourcePath=record['resourcePath'],
                license=record['license'], status='exact configuration resource; other JAR classes remain to be sourced')]
        else:
            target = directory / record['archiveFile']
            download(record['url'], target, record['archiveSha256'])
            member_values = check_archive_members(target.read_bytes(), record)
            if coordinate == PSL_COORDINATE:
                binary = check_file(directory, next(item for item in binaries
                                                    if item.get('sha256') == record['binarySha256'])).read_bytes()
                with zipfile.ZipFile(io.BytesIO(binary)) as jar:
                    if jar.read('okhttp3/internal/publicsuffix/publicsuffixes.gz') != member_values['generatedPath']:
                        raise ValueError('Maven OkHttp PSL resource is not generated from the pinned upstream source')
                    if jar.read('okhttp3/internal/publicsuffix/NOTICE') != member_values['noticePath']:
                        raise ValueError('Maven OkHttp PSL NOTICE differs from pinned upstream source')
            component['sourceForms'] = [dict(kind=record['kind'], file=record['archiveFile'],
                sha256=record['archiveSha256'], commit=record['commit'], url=record['url'])]
        pom_path = directory / component.get('pom', {}).get('file', 'poms/' + coordinate.replace(':', '/') + '.pom')
        download(record['pomUrl'], pom_path, record['pomSha256'])
        component['pom'] = dict(file=pom_path.relative_to(directory).as_posix(), sha256=record['pomSha256'],
                               license=record['pomLicense'])
    mpl = directory / 'licenses/MPL-2.0.txt'
    mpl.parent.mkdir(parents=True, exist_ok=True)
    mpl.write_bytes((ROOT / 'docs/notices/spdx/MPL-2.0.txt').read_bytes())
    converter = directory / 'tools/source_delivery.py'
    converter.parent.mkdir(parents=True, exist_ok=True)
    converter.write_bytes(Path(__file__).read_bytes())
    manifest['supplementalFiles'] = [dict(file=p.relative_to(directory).as_posix(), sha256=digest_file(p))
                                     for p in (mpl, converter)]
    manifest['formatVersion'] = 2
    (directory / 'manifest.json').write_text(json.dumps(manifest, ensure_ascii=False, indent=2,
                                                        sort_keys=True) + '\n', encoding='utf-8')
    validate_tree(directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    command = commands.add_parser('collect')
    command.add_argument('--directory', type=Path, required=True)
    command = commands.add_parser('psl')
    command.add_argument('--input', type=Path, required=True)
    command.add_argument('--output', type=Path, required=True)
    command = commands.add_parser('verify')
    command.add_argument('--directory', type=Path)
    command.add_argument('--archive', type=Path)
    args = parser.parse_args()
    if args.command == 'collect':
        collect(args.directory.resolve())
    elif args.command == 'psl':
        args.output.write_bytes(gzip.compress(psl_payload(args.input.read_bytes()), mtime=0))
    elif args.directory:
        validate_tree(args.directory.resolve())
    elif args.archive:
        verify_tar(args.archive.resolve())
    else:
        parser.error('verify requires --directory or --archive')


if __name__ == '__main__':
    main()
