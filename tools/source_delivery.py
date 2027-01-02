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
        'r8Commit': 'c331a820ddae7dea41f41a04375b784486d0f705',
        'r8SourceUrl': 'https://r8.googlesource.com/r8/+archive/c331a820ddae7dea41f41a04375b784486d0f705.tar.gz',
        'r8SourceContentSha256': '470929eb784cffc2acc63a49f42bd524fd75a23b401f063a63f7703ef945e5f7',
        'r8SourceFile': 'upstream/r8-c331a820ddae7dea41f41a04375b784486d0f705.tar.gz',
        'r8ConfigurationUrl': 'https://storage.googleapis.com/r8-releases/raw/main/c331a820ddae7dea41f41a04375b784486d0f705/desugar_jdk_libs_configuration_jdk11.zip',
        'r8ConfigurationSha256': 'aa367fea30dbb3ce2902399528997d2fedc1e505897aee506a092108bcc1615f',
        'r8ConfigurationFile': 'upstream/r8-c331a820ddae7dea41f41a04375b784486d0f705-desugar_jdk_libs_configuration_jdk11.zip',
        'conversionUrl': 'https://storage.googleapis.com/r8-deps/06f011cdb1f21ce902e1b653c3784c28ddfe28ed',
        'conversionSha1': '06f011cdb1f21ce902e1b653c3784c28ddfe28ed',
        'conversionSha256': 'd11d01adfb9852a3700dc9dfccf2414e06f4fe93407e138d74e0f0c7780e7615',
        'conversionFile': 'upstream/custom_conversion-06f011cdb1f21ce902e1b653c3784c28ddfe28ed.tar.gz',
        'conversionJarSha256': '39c0b63eb271bfdb4d252fb0e5957b6ee5cc7822e39dd87ba30877e0637d34ca',
        'implementationUrl': 'https://storage.googleapis.com/r8-deps/e4c206c7bdfe1415cd2716a1d59d699a80bc63dd',
        'implementationSha1': 'e4c206c7bdfe1415cd2716a1d59d699a80bc63dd',
        'implementationSha256': '0f53560ac4d410f200c77bfa0adb881ac2171c4b5324e8355d43a49ed18fe17b',
        'implementationFile': 'upstream/desugar_jdk_libs_11-e4c206c7bdfe1415cd2716a1d59d699a80bc63dd.tar.gz',
        'implementationJarSha256': '1e8cfabbfdef6d25b711ad298b6a808c6343d4bd3bf31c33d05b36764e4ed501',
        'implementationCommit': '73170c345e6a762fc6a1f0301bb15218850023ef',
        'r8JarUrl': 'https://storage.googleapis.com/r8-releases/raw/main/c331a820ddae7dea41f41a04375b784486d0f705/r8.jar',
        'r8JarFile': 'upstream/r8-c331a820ddae7dea41f41a04375b784486d0f705.jar',
        'r8JarSha256': '3f32e322d723c65e17b06e948d8c855c14e4939a2112e1e6c71b9fda128e7c87',
        'r8JarSha1': 'd093f8e85ead152c6ce9ca294462f04294fad235',
        'r8JarVersionPath': 'r8-version.properties',
        'android33Url': 'https://storage.googleapis.com/r8-deps/53e8c839d3ec4de175784dddb64731c3a68f9579',
        'android33Sha1': '53e8c839d3ec4de175784dddb64731c3a68f9579',
        'android33Sha256': '68cfc922dc01711396b1e4dd234b291b04ba7943a5999fbf98920e46b83645a4',
        'android33File': 'upstream/lib-v33-53e8c839d3ec4de175784dddb64731c3a68f9579.tar.gz',
        'android33JarPath': 'lib-v33/android.jar',
        'android33JarSha256': '14261d2817d558e7fbbf9848216c4f6ec37c134353325eab230acf2af0c25fe7',
        'android34Url': 'https://storage.googleapis.com/r8-deps/0b366542a5c6536e93da29e5f13bd320df6e2e34',
        'android34Sha1': '0b366542a5c6536e93da29e5f13bd320df6e2e34',
        'android34Sha256': '1061bff8eeb9fb219e3969b23be6ddcaec9d04fe22891af723304a9e552bb959',
        'android34File': 'upstream/lib-v34-0b366542a5c6536e93da29e5f13bd320df6e2e34.tar.gz',
        'android34JarPath': 'lib-v34/android.jar',
        'android34JarSha256': '274fa47a53d8ab9b5daa5dc5250e7d03d91353700e3d766b223396a2a8351b92',
        'libraryDesugarSourceManifestSha256': '80cafa66b65eb96c499e64f4f33fe563b6e2f085301bf5b8b1a45b0a33187ed1',
        'r8InputPins': {
            'third_party/openjdk/custom_conversion.tar.gz.sha1': '06f011cdb1f21ce902e1b653c3784c28ddfe28ed',
            'third_party/openjdk/desugar_jdk_libs_11.tar.gz.sha1': 'e4c206c7bdfe1415cd2716a1d59d699a80bc63dd',
            'third_party/android_jar/lib-v33.tar.gz.sha1': '53e8c839d3ec4de175784dddb64731c3a68f9579',
            'third_party/android_jar/lib-v34.tar.gz.sha1': '0b366542a5c6536e93da29e5f13bd320df6e2e34',
            'third_party/openjdk/jdk8/linux-x86.tar.gz.sha1': '27bfc31a3ee6d304ce97dbc006d6af54de8c1099',
        },
        'r8SourceFiles': {
            'LICENSE': '68834f116f8ff545f05d14753357b620748156d60ee36b26beab4cb3f317efe4',
            'src/library_desugar/jdk11/desugar_jdk_libs.json': '0e16dfdf4cb66b42a9ae257877be1d31e02fc95dc07d419f5e5be0a84716b395',
            'tools/create_maven_release.py': 'acd7952b9f900ded3b387d4035dc38a9c1fe3b0d496603bd64291e9e67b66744',
            'src/test/java/com/android/tools/r8/desugar/desugaredlibrary/customconversion/GenerateCustomConversion.java': '9eab1d4902334b0a579a338383a2f2e3093213deaa04073c3478df6523111251',
            'src/test/java/com/android/tools/r8/desugar/desugaredlibrary/customconversion/CustomConversionAsmRewriteDescription.java': 'bbb7b380a5723918c4608e265a227ef8d864a7fdc824246bbd49b29ec3f33274',
            'src/test/java/com/android/tools/r8/desugar/desugaredlibrary/customconversion/GenerateCustomConversionTest.java': 'd04aecb8035c0823365c76283d91d6c4ac08f69389951b6cda3ebccd6b81ea62',
            'src/test/testbase/java/com/android/tools/r8/transformers/ClassFileTransformer.java': '326f9f9a23cd5f0cd25c09b12e328b690dd92719c1ef80db1dc29b880f8fa61d',
            'src/test/testbase/java/com/android/tools/r8/transformers/ClassTransformer.java': 'bac82b8254b57663e2014ca7da0ef538cc85a2cc454fd385d762a9373428904f',
            'src/test/testbase/java/com/android/tools/r8/transformers/MethodTransformer.java': '2ee5d1524a73fe58be6590577e428fb0db4d44f81a832c5bb4a971b5df1005db',
            'src/test/testbase/java/com/android/tools/r8/ToolHelper.java': 'fd2b5281fdc018f48d6622038258b5f8a1a3af6504ab9a46cfb8e2da7e5a8ee4',
            'src/main/java/com/android/tools/r8/ir/desugar/desugaredlibrary/specificationconversion/DesugaredLibraryConverter.java': '881767e5731a28ae5b03a6b302c5edf6deaef612b0d6dade2f943e459fea3141',
            'src/main/java/com/android/tools/r8/ir/desugar/desugaredlibrary/specificationconversion/HumanToMachineSpecificationConverter.java': '5c1486bd34d0bc871204e3d28f017f2a01e1ddfbd41420fcf06b67428bb2f5e2',
            'src/main/java/com/android/tools/r8/ir/desugar/desugaredlibrary/specificationconversion/HumanToMachinePrefixConverter.java': '18c97997790cf41a46e198f89b17ad61abd071b7f12787647d37cc68b4a459a4',
            'src/main/java/com/android/tools/r8/ir/desugar/desugaredlibrary/machinespecification/MultiAPILevelMachineDesugaredLibrarySpecificationJsonExporter.java': 'ef4769dc148c04147d22bfe81bd0d57cbc1661aea66a97cc7fc80aa2774bba43',
            'src/main/java/com/android/tools/r8/ir/desugar/desugaredlibrary/lint/GenerateDesugaredLibraryLintFiles.java': '70b1973803402ba3a8da5089286842411f6ac2564d993ce39728f84cefc058cb',
            'd8_r8/library_desugar/build.gradle.kts': 'd83e4d96fb6049827c0e4a5b589c81583f634e073042df66ac6fe1afbc78078e',
            'd8_r8/commonBuildSrc/src/main/kotlin/DependenciesPlugin.kt': '936e3505cf2d9f09c396bea63ebf3b5640870a8705716936287a612dce95a75f',
        },
        'resources': {
            'LICENSE': '68834f116f8ff545f05d14753357b620748156d60ee36b26beab4cb3f317efe4',
            'META-INF/desugar/d8/desugar.json': 'b7710e2d17b8a93c7d95fd4754a305b98e3d1e93ccfedc3f2445f17303e80290',
            'META-INF/desugar/d8/lint/compile_api_level_30/desugared_apis_30_1.txt': '5294853242d992b8c5cb83cccded760a24e12431513162d967ae8f3fc3223421',
            'META-INF/desugar/d8/lint/compile_api_level_30/desugared_apis_30_21.txt': '3086b1559336d7aff5e69331b6503e365089d58e761ff62ce5a6ef5cc52ef04b',
        },
        'classSources': {
            'java/adapter/AndroidVersionTest.class': ('006b2f2ecf1f6046ab9c9fa63b5c903419566e457981a333f4b8ddf1f88f6026', 'src/library_desugar/java/java/adapter/AndroidVersionTest.java'),
            'java/adapter/HybridFileSystemProvider.class': ('4749c8ea7c322a27ea35748b5b6ad7f36c5ea4da7c6c8c7493b7844759591dd7', 'src/library_desugar/java/java/adapter/HybridFileSystemProvider.java'),
            'java/adapter/HybridFileTypeDetector$PlatformFileTypeDetector.class': ('a4d7ce52f3402ef075f1744c5e7d5c62434171454ade5b0853607ecdaf95e128', 'src/library_desugar/java/java/adapter/HybridFileTypeDetector.java'),
            'java/adapter/HybridFileTypeDetector.class': ('36c7456b77583a4410195762f769743168f9e5bd29c9146262e7dc3a313298a0', 'src/library_desugar/java/java/adapter/HybridFileTypeDetector.java'),
            'java/nio/channels/DesugarChannels.class': ('b0df97f16bff37c6f788fe6ba4de9add481cc041483b42edfc3ac91712c87611', 'src/library_desugar/java/java/nio/channels/DesugarChannels.java'),
            'java/nio/file/FileApiFlips.class': ('83f2007e1b44381a3f1c061071859e94d9d766ee4d7b3872128c494fbcc43c73', 'src/library_desugar/java/java/nio/file/FileApiFlips.java'),
            'java/nio/file/PathApiFlips$DirectoryStreamFilterWrapper.class': ('27958918942a9547a0f6d78e7a60cd54abd5a7a9ce5983961971788e14fc058d', 'src/library_desugar/java/java/nio/file/PathApiFlips.java'),
            'java/nio/file/PathApiFlips$DirectoryStreamPathWrapper.class': ('19da7e7c22e8350fdaa7a65e0799501a1e0ffc653bcd5829bcb064f652ec11b3', 'src/library_desugar/java/java/nio/file/PathApiFlips.java'),
            'java/nio/file/PathApiFlips$IterablePathWrapper.class': ('54e57d5e791df59e93d4ce807f4f2889ef6b49ccddb446d865e87460a6f153b5', 'src/library_desugar/java/java/nio/file/PathApiFlips.java'),
            'java/nio/file/PathApiFlips$IteratorPathWrapper.class': ('6d1787a2d9e97984ffb64b545553615fa1502a97f6ee92ba20a83eb042853b85', 'src/library_desugar/java/java/nio/file/PathApiFlips.java'),
            'java/nio/file/PathApiFlips.class': ('ce0230ac82de5ca56e830dcab7bba71e8c6e276534725d90de4857358500bc76', 'src/library_desugar/java/java/nio/file/PathApiFlips.java'),
            'java/nio/file/WatchEventKindConversions.class': ('6a1cd2150f3d21e80884c1421a4fdc05d8d311816c9046ab78ce028db471a906', 'src/library_desugar/java/java/nio/file/WatchEventKindConversions.java'),
            'java/nio/file/attribute/FileAttributeConversions$1.class': ('b065f0b68b7ae9b2a7fdc4201dafc349f313f744ea29df64b15a31bbb6e31652', 'src/library_desugar/java/java/nio/file/attribute/FileAttributeConversions.java'),
            'java/nio/file/attribute/FileAttributeConversions$2.class': ('525cffc85bee2fb26248ead536a3cd29e786220838cc7f7508f1a1783b8ecfe2', 'src/library_desugar/java/java/nio/file/attribute/FileAttributeConversions.java'),
            'java/nio/file/attribute/FileAttributeConversions.class': ('0358d7f3d8b8ab7750dcb4cd49a8f06016f5164c502fef99401f8632ae23dfc6', 'src/library_desugar/java/java/nio/file/attribute/FileAttributeConversions.java'),
            'java/time/TimeConversions.class': ('c130bbcee45720a75082ec1e344467146b1335b2c9741fee908099efd0a2136f', 'src/library_desugar/java/java/time/TimeConversions.java'),
            'java/util/ConversionRuntimeException.class': ('37d851a7e6ee65b53c06a22c5441a584d046ac555efdb110524f8cc5a9c88980', 'src/library_desugar/java/java/util/ConversionRuntimeException.java'),
            'java/util/DoubleSummaryStatisticsConversions.class': ('f359f396282d5f8cbcabccaf8015d81ed7858dfa18fddb4ce074309597574fd6', 'src/library_desugar/java/java/util/DoubleSummaryStatisticsConversions.java'),
            'java/util/IntSummaryStatisticsConversions.class': ('384f67e1c49645cd7af396dbcd7afaf6d9b3d581f1a9c34186b4ccb460ceec2c', 'src/library_desugar/java/java/util/IntSummaryStatisticsConversions.java'),
            'java/util/LongSummaryStatisticsConversions.class': ('bc802af9ad742d5eab2001752aa7bf518418e2e4f9eb79d89967ae7b0240e345', 'src/library_desugar/java/java/util/LongSummaryStatisticsConversions.java'),
            'java/util/OptionalConversions.class': ('b015322199e9cebd62c3b703ba56e7fe999d8029b48e7fe915e8f3e0a20843c0', 'src/library_desugar/java/java/util/OptionalConversions.java'),
            'java/util/stream/FlatMapApiFlips$DoubleFunctionStreamWrapper.class': ('86650f62d96c5eeba3bb405bd12210eaf50665a7dbfa91fb5ad8fed014396f67', 'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java'),
            'java/util/stream/FlatMapApiFlips$FunctionStreamWrapper.class': ('252bbbc0391e5ac817feefee0559233dd0dbc921784943b21cee2880dfd27915', 'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java'),
            'java/util/stream/FlatMapApiFlips$IntFunctionStreamWrapper.class': ('5dbcc788accc3808aa4088e7655af25b596e60f7855f9ca395760ca21286cbd4', 'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java'),
            'java/util/stream/FlatMapApiFlips$LongFunctionStreamWrapper.class': ('b5c0046c3a19fc45d4bff50198ef0a4c2e980ced115a20da8a9875ef3e45eb17', 'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java'),
            'java/util/stream/FlatMapApiFlips.class': ('4c7b686fe11ac9725664ff8d44e1cf7d448aa5519a3e954be2f4ec2f314b95bb', 'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java'),
            'java/util/stream/StackWalkerApiFlips$FunctionStreamWrapper.class': ('234d2b05f064304490e1c0323513d9cf32a9a7fab8703fab7c82d6199a5b303b', 'src/library_desugar/java/java/util/stream/StackWalkerApiFlips.java'),
            'java/util/stream/StackWalkerApiFlips.class': ('fc16baff30c42318858d61142cd98fb03273d6c3fad8704337d0e00412d2d8c4', 'src/library_desugar/java/java/util/stream/StackWalkerApiFlips.java'),
            'java/util/stream/StreamApiFlips.class': ('0c9f21e2f97c2b58d349f9fd3e6876d9bc7df88b94d3dddc7678801c2c95d00a', 'src/library_desugar/java/java/util/stream/StreamApiFlips.java'),
        },
        'classSourceFiles': {
            'src/library_desugar/java/java/adapter/AndroidVersionTest.java': '8d3b3ed2cddf648c5b65eb9c8d231b68bd7e46bd5d9aa8e9f86c287098227f42',
            'src/library_desugar/java/java/adapter/HybridFileSystemProvider.java': '204a6c42f5729833a02ce9ddc27b63e1d580ca2687abfa7d4a08b1229f08691c',
            'src/library_desugar/java/java/adapter/HybridFileTypeDetector.java': 'c91dfe3521c293ccc6bf27a77f6a826b935a4e660751a50a3e9ec1a56004f74b',
            'src/library_desugar/java/java/nio/channels/DesugarChannels.java': 'bc63abc4f7ed3dabd571cc2c11049fd0f49a166777457d35916113b980ae18f4',
            'src/library_desugar/java/java/nio/file/FileApiFlips.java': '11b5ca8d5b9e6cdb94825bc55a4b5b6f2a769ebf3b44ded92e34ba3979c8d978',
            'src/library_desugar/java/java/nio/file/PathApiFlips.java': '512a078c390c6966d376a66e3c91bba8a775ad8f775e0c454b6e46defb59f325',
            'src/library_desugar/java/java/nio/file/WatchEventKindConversions.java': 'e30ece0c6c68b7539538741fdb08df57c28a4cb069e1a6ce32829e70ba762bae',
            'src/library_desugar/java/java/nio/file/attribute/FileAttributeConversions.java': 'e96a247f6f8ce3c0de2a628673431e21cd86fe32eae356d5219c5d0fa49d0755',
            'src/library_desugar/java/java/time/TimeConversions.java': 'c29b02d5ceaf8ca4f4a6b07cc506c9b57ed141506e851587b1d9730f9394e87f',
            'src/library_desugar/java/java/util/ConversionRuntimeException.java': '07267f8bc0deb0cbea11259cc0199c21f185cf84435b9ecd609eb097b09a75c2',
            'src/library_desugar/java/java/util/DoubleSummaryStatisticsConversions.java': 'e9112436bc632f838f8e57eb759c4fb3d1f87014240895f9ef3a65511000a6da',
            'src/library_desugar/java/java/util/IntSummaryStatisticsConversions.java': '3e9db24ce9316caa3855389469a804cd542d7beade79620a09eceb847915d164',
            'src/library_desugar/java/java/util/LongSummaryStatisticsConversions.java': '84e7f3b9e390b2528fa0b995beae4259548aca9374afca7ace70a7cdae06bcc8',
            'src/library_desugar/java/java/util/OptionalConversions.java': '329307ead224c8d81ef32faff582c3d4bd388a27446a4fa4d111dad91681f333',
            'src/library_desugar/java/java/util/stream/FlatMapApiFlips.java': 'ca8520c11152491e3a96f91f2f1348bbede91017ff560875d952b067c077eb43',
            'src/library_desugar/java/java/util/stream/StackWalkerApiFlips.java': '589aae1f133aa7a422dff465caf6bca9d4acaf55059d43594fa2375b111dd342',
            'src/library_desugar/java/java/util/stream/StreamApiFlips.java': '9485d12d744d5d74f9c451cdf8507d44e0f88f6945f488196334e627173f8a11',
        },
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


def sha1(data):
    return hashlib.sha1(data).hexdigest()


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


def tar_gz_member_bytes(data, name):
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
        return member_bytes(archive, name)


def check_r8_source_archive(data, record):
    if set(source for _, source in record['classSources'].values()) != set(record['classSourceFiles']):
        raise ValueError('R8 class source inventory is inconsistent')
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
        for name, expected in record['r8SourceFiles'].items():
            if sha(member_bytes(archive, name)) != expected:
                raise ValueError('R8 source member hash mismatch: ' + name)
        for name, expected in record['r8InputPins'].items():
            if member_bytes(archive, name).decode('utf-8').strip() != expected:
                raise ValueError('R8 pinned input hash mismatch: ' + name)
        for source, expected in record['classSourceFiles'].items():
            if sha(member_bytes(archive, source)) != expected:
                raise ValueError('R8 class source file hash mismatch: ' + source)
        source_entries = []
        content_entries = []
        for member in archive.getmembers():
            contents = archive.extractfile(member).read() if member.isfile() else b''
            digest = sha(contents) if member.isfile() else 'DIR:' + str(member.type)
            content_entries.append((member.name, digest))
            if (member.isfile() and member.name.startswith('src/library_desugar/java/')
                    and member.name.endswith('.java')):
                source_entries.append((member.name, digest))
    source_entries.sort()
    manifest = ''.join(f'{digest}  {name}\n' for name, digest in source_entries).encode('utf-8')
    if sha(manifest) != record['libraryDesugarSourceManifestSha256']:
        raise ValueError('R8 library_desugar source manifest hash mismatch')
    content_entries.sort()
    content_manifest = ''.join(f'{digest}  {name}\n' for name, digest in content_entries).encode('utf-8')
    if sha(content_manifest) != record['r8SourceContentSha256']:
        raise ValueError('R8 source tree content hash mismatch')


def verify_configuration(component, binary, record, get_file):
    with zipfile.ZipFile(io.BytesIO(binary)) as jar:
        entries = {name: jar.read(name) for name in jar.namelist() if not name.endswith('/')}
    if sha(entries.get(record['resourcePath'], b'')) != record['resourceSha256']:
        raise ValueError('Desugar configuration resource differs from pinned source form')
    expected_entries = set(record['classSources']) | set(record['resources'])
    if set(entries) != expected_entries:
        raise ValueError('Desugar configuration JAR entries differ from pinned R8 provenance map')
    for path, expected in record['resources'].items():
        if sha(entries[path]) != expected:
            raise ValueError('Desugar configuration resource hash mismatch: ' + path)
    if set(source for _, source in record['classSources'].values()) != set(record['classSourceFiles']):
        raise ValueError('R8 class source inventory is inconsistent')
    if (sha(entries['LICENSE']) != record['r8SourceFiles']['LICENSE'] or
            entries[record['resourcePath']] != get_file(record['file'])):
        raise ValueError('Desugar configuration resources do not match pinned source forms')
    for path, (expected, _) in record['classSources'].items():
        if sha(entries[path]) != expected:
            raise ValueError('Desugar configuration class hash mismatch: ' + path)
    forms = {}
    for form in component.get('sourceForms', []):
        kind = form.get('kind')
        if kind in forms:
            raise ValueError('Duplicate desugar configuration source form: ' + str(kind))
        forms[kind] = form
    requirements = {
        'configuration-resource': (record['file'], record['resourceSha256']),
        'r8-commit-configuration-archive': (record['r8ConfigurationFile'], record['r8ConfigurationSha256']),
        'configuration-conversion-archive': (record['conversionFile'], record['conversionSha256']),
        'configuration-implementation-archive': (record['implementationFile'], record['implementationSha256']),
        'r8-release-jar': (record['r8JarFile'], record['r8JarSha256']),
        'android-sdk-33': (record['android33File'], record['android33Sha256']),
        'android-sdk-34': (record['android34File'], record['android34Sha256']),
    }
    if set(forms) != set(requirements) | {'r8-source-archive'}:
        raise ValueError('Desugar configuration source forms differ from pinned generation inputs')
    data = {}
    for kind, (path, expected) in requirements.items():
        form = forms[kind]
        if safe_path(form.get('file')) != path or form.get('sha256') != expected:
            raise ValueError('Desugar configuration source form mismatch: ' + kind)
        item = get_file(path)
        if item is None or sha(item) != expected:
            raise ValueError('Desugar configuration source material missing/changed: ' + kind)
        data[kind] = item
    r8_form = forms['r8-source-archive']
    if safe_path(r8_form.get('file')) != record['r8SourceFile'] or r8_form.get('sha256') is None:
        raise ValueError('Desugar configuration R8 source form mismatch')
    if r8_form.get('commit') != record['r8Commit']:
        raise ValueError('Desugar configuration R8 source commit mismatch')
    data['r8-source-archive'] = get_file(record['r8SourceFile'])
    if data['r8-source-archive'] is None or sha(data['r8-source-archive']) != r8_form['sha256']:
        raise ValueError('Desugar configuration R8 source material missing/changed')
    if data['configuration-resource'] != entries[record['resourcePath']]:
        raise ValueError('Desugar configuration source form is not the exact JAR resource')
    check_r8_source_archive(data['r8-source-archive'], record)
    group, module, version = CONFIG_COORDINATE.split(':')
    base = f"{group.replace('.', '/')}/{module}/{version}/{module}-{version}"
    with zipfile.ZipFile(io.BytesIO(data['r8-commit-configuration-archive'])) as archive:
        jar_bytes = archive.read(base + '.jar')
        pom_bytes = archive.read(base + '.pom')
        if jar_bytes != binary:
            raise ValueError('Pinned R8 configuration archive JAR differs from Maven binary')
        pom = component.get('pom')
        if not pom or get_file(pom['file']) != pom_bytes:
            raise ValueError('Pinned R8 configuration archive POM differs from Maven POM')
        if archive.read(base + '.jar.sha1').decode('utf-8').strip() != sha1(jar_bytes):
            raise ValueError('Pinned R8 configuration archive JAR SHA-1 mismatch')
        if archive.read(base + '.pom.sha1').decode('utf-8').strip() != sha1(pom_bytes):
            raise ValueError('Pinned R8 configuration archive POM SHA-1 mismatch')
    conversion = data['configuration-conversion-archive']
    if sha1(conversion) != record['conversionSha1']:
        raise ValueError('Pinned R8 conversion archive SHA-1 mismatch')
    conversion_jar = tar_gz_member_bytes(conversion, 'custom_conversion/library_desugar_conversions.jar')
    if sha(conversion_jar) != record['conversionJarSha256']:
        raise ValueError('Pinned R8 conversion JAR hash mismatch')
    with zipfile.ZipFile(io.BytesIO(conversion_jar)) as archive:
        conversion_classes = {name: archive.read(name)
                              for name in archive.namelist() if name.endswith('.class')}
    if conversion_classes != {path: entries[path] for path in record['classSources']}:
        raise ValueError('Desugar configuration classes differ from pinned R8 custom conversion output')
    implementation = data['configuration-implementation-archive']
    if sha1(implementation) != record['implementationSha1']:
        raise ValueError('Pinned desugar implementation archive SHA-1 mismatch')
    implementation_jar = tar_gz_member_bytes(implementation, 'desugar_jdk_libs_11/desugar_jdk_libs.jar')
    if sha(implementation_jar) != record['implementationJarSha256']:
        raise ValueError('Pinned desugar implementation JAR hash mismatch')
    implementation_hash = tar_gz_member_bytes(implementation,
        'desugar_jdk_libs_11/desugar_jdk_libs_hash').decode('utf-8').strip()
    if (implementation_hash != record['implementationCommit'] or
            implementation_hash != UPSTREAM[DESUGAR_COORDINATE]['commit']):
        raise ValueError('Pinned desugar implementation source commit mismatch')
    r8_jar = data['r8-release-jar']
    if sha1(r8_jar) != record['r8JarSha1']:
        raise ValueError('Pinned R8 release JAR SHA-1 mismatch')
    with zipfile.ZipFile(io.BytesIO(r8_jar)) as archive:
        version_lines = archive.read(record['r8JarVersionPath']).decode('utf-8').splitlines()
    if (f"version.sha={record['r8Commit']}" not in version_lines or
            f"version.version={record['r8Commit']}" not in version_lines):
        raise ValueError('Pinned R8 release JAR does not embed the pinned R8 revision')
    for suffix in ('33', '34'):
        archive_bytes = data['android-sdk-' + suffix]
        if sha1(archive_bytes) != record['android' + suffix + 'Sha1']:
            raise ValueError('Pinned Android SDK archive SHA-1 mismatch: ' + suffix)
        android_jar = tar_gz_member_bytes(archive_bytes, record['android' + suffix + 'JarPath'])
        if sha(android_jar) != record['android' + suffix + 'JarSha256']:
            raise ValueError('Pinned Android SDK JAR hash mismatch: ' + suffix)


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
            verify_configuration(component, binary, record, get_file)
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


def download_raw(url, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    temporary = target.with_suffix(target.suffix + '.part')
    request = urllib.request.Request(url, headers={'User-Agent': 'rime-lince-source-delivery/1'})
    with urllib.request.urlopen(request, timeout=120) as response, temporary.open('wb') as output:
        while True:
            block = response.read(1024 * 1024)
            if not block:
                break
            output.write(block)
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
            component['sourceForms'] = [dict(kind='configuration-resource', file=record['file'],
                sha256=sha(config), binarySha256=record['binarySha256'],
                resourcePath=record['resourcePath'], license=record['license'],
                status='exact configuration resource generated from pinned R8 revision')]
            r8_source_path = directory / record['r8SourceFile']
            if not r8_source_path.is_file():
                download_raw(record['r8SourceUrl'], r8_source_path)
            else:
                try:
                    check_r8_source_archive(r8_source_path.read_bytes(), record)
                except ValueError:
                    download_raw(record['r8SourceUrl'], r8_source_path)
            try:
                check_r8_source_archive(r8_source_path.read_bytes(), record)
            except ValueError as error:
                raise ValueError('Downloaded R8 source archive failed pinned content verification') from error
            component['sourceForms'].append(dict(kind='r8-source-archive',
                file=record['r8SourceFile'], sha256=digest_file(r8_source_path),
                url=record['r8SourceUrl'], commit=record['r8Commit']))
            downloads = [
                ('r8-commit-configuration-archive', 'r8ConfigurationUrl', 'r8ConfigurationFile',
                 'r8ConfigurationSha256'),
                ('configuration-conversion-archive', 'conversionUrl', 'conversionFile',
                 'conversionSha256'),
                ('configuration-implementation-archive', 'implementationUrl', 'implementationFile',
                 'implementationSha256'),
                ('r8-release-jar', 'r8JarUrl', 'r8JarFile', 'r8JarSha256'),
                ('android-sdk-33', 'android33Url', 'android33File', 'android33Sha256'),
                ('android-sdk-34', 'android34Url', 'android34File', 'android34Sha256'),
            ]
            for kind, url_key, file_key, sha_key in downloads:
                target = directory / record[file_key]
                download(record[url_key], target, record[sha_key])
                component['sourceForms'].append(dict(kind=kind, file=record[file_key],
                    sha256=record[sha_key], url=record[url_key]))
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
