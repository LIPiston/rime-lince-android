import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import java.util.zip.ZipFile
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.testing.Test

plugins {
    id("org.fcitx.fcitx5.android.app-convention")
    id("org.fcitx.fcitx5.android.native-app-convention")
    id("org.fcitx.fcitx5.android.build-metadata")
    id("org.fcitx.fcitx5.android.data-descriptor")
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val packageBase = "org.fcitx.fcitx5.android"
val flavorFx = "fx"
val imeSettingsActivity = "$packageBase.ui.main.MainActivity"
val inputDiagnostics = providers.gradleProperty("inputDiagnostics").orNull == "true"

android {
    namespace = packageBase

    defaultConfig {
        applicationId = "io.github.lipiston.rimelince"
        buildConfigField("boolean", "INPUT_DIAGNOSTICS", inputDiagnostics.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["appLabel"] = "@string/direct_rime_app_name"
        resValue("string", "ime_settings_activity", imeSettingsActivity)

        @Suppress("UnstableApiUsage")
        externalNativeBuild {
            cmake {
                arguments("-DINPUT_DIAGNOSTICS=${if (inputDiagnostics) "ON" else "OFF"}")
                targets("direct-rime")
            }
        }
    }

    flavorDimensions += "brand"
    productFlavors {
        create(flavorFx) {
            dimension = "brand"
            buildConfigField("boolean", "IS_FX_BUILD", "true")
        }
    }

    buildFeatures {
        viewBinding = true
        resValues = true
        prefab = false
    }
    externalNativeBuild.cmake.path = file("../direct-rime/src/main/cpp/CMakeLists.txt")

    buildTypes {
        release {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round")
            resValue("string", "app_name", "猞猁拼音")
            proguardFile("proguard-rules.pro")
        }
        debug {
            resValue("mipmap", "app_icon", "@mipmap/ic_launcher_debug")
            resValue("mipmap", "app_icon_round", "@mipmap/ic_launcher_round_debug")
            resValue("string", "app_name", "猞猁拼音")
        }
    }


    sourceSets.getByName("main").kotlin.srcDir("../direct-rime/src/engine/java")
    sourceSets.getByName("androidTest").assets.srcDir("../direct-rime/src/main/assets")

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
        // 应用默认资源为简体中文，依赖库的限定语言资源只保留简体中文。
        localeFilters += "zh-rCN"
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // Let JVM unit tests exercise code that logs via android.util.Log: the stubbed
            // android.jar otherwise throws "Stub!" on every call. Framework layout
            // regressions use Robolectric; parser and validator tests use the stubs.
            isReturnDefaultValues = true
        }
    }
}

tasks.withType<Test>().configureEach {
    // Robolectric retains framework resource tables for each SDK sandbox.
    // Give the serial worker enough heap to load another Android resource
    // archive near the end of the full suite.
    maxHeapSize = "1536m"
    maxParallelForks = 1
}

// Validate only checked-in assets; builds never depend on a maintainer's skill directory.
val verifyAssistantAssets = tasks.register("verifyAssistantAssets") {
    group = "verification"
    description = "Verify bundled layout skill manifest"
    val assistantRoot = layout.projectDirectory.dir("../docs/assistants")
    inputs.dir(assistantRoot)
    doLast {
        fun verify(kind: String, manifestName: String, canonicalLf: Boolean) {
            val root = assistantRoot.dir(kind).asFile
            val manifest = JsonSlurper().parse(root.resolve(manifestName)) as? Map<*, *>
                ?: error("Invalid $kind assistant manifest")
            require(manifest["version"].toString() == "1") { "Unsupported $kind assistant manifest" }
            val rawFiles = manifest["files"] as? Map<*, *>
                ?: error("Missing $kind assistant manifest files")
            require(rawFiles.isNotEmpty()) { "Empty $kind assistant manifest" }
            val files = rawFiles.entries.associate { (path, hash) ->
                require(path is String && path.isNotBlank() && !path.startsWith("/") &&
                    !path.contains('\\') && path.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                    "Invalid $kind assistant asset path: $path"
                }
                require(hash is String && hash.matches(Regex("[0-9a-f]{64}"))) {
                    "Invalid $kind assistant asset hash: $path"
                }
                path to hash
            }
            val actual = fileTree(root).files.filter { it.isFile }.map {
                it.relativeTo(root).invariantSeparatorsPath
            }.filterNot { kind == "layout" && it in setOf("system.md", manifestName) }.toSet()
            require(files.keys == actual) {
                "$kind assistant manifest differs from bundled files: missing=${actual - files.keys}, extra=${files.keys - actual}"
            }
            files.forEach { (path, expected) ->
                val file = root.resolve(path)
                require(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) {
                    "$kind assistant asset escapes its bundle: $path"
                }
                val bytes = file.readBytes().let {
                    if (!canonicalLf) it else StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(it)).toString().replace("\r\n", "\n")
                        .toByteArray(StandardCharsets.UTF_8)
                }
                val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                require(actualHash == expected) { "$kind assistant asset changed: $path" }
            }
            logger.lifecycle("Verified $kind assistant assets: ${files.size} files")
        }
        verify("layout", "skill-manifest.json", canonicalLf = true)
    }
}
tasks.named("preBuild") { dependsOn(verifyAssistantAssets) }

// Preserve license and notice files from the exact resolved runtime artifacts. Android Gradle
// normally strips META-INF license resources, and the legacy packaging exclusion also removed
// AndroidX's per-artifact LICENSE.txt files.
val mavenLicenseAssets = layout.buildDirectory.dir("generated/maven-license-notices")
val mavenRuntimeArtifactViews = mutableMapOf<String, org.gradle.api.artifacts.ArtifactCollection>()
val aboutLibrariesJson = mapOf(
    "fxDebugRuntimeClasspath" to layout.buildDirectory.file("generated/aboutLibraries/fxDebug/res/raw/aboutlibraries.json"),
    "fxReleaseRuntimeClasspath" to layout.buildDirectory.file("generated/aboutLibraries/fxRelease/res/raw/aboutlibraries.json")
)
fun reconcileAboutLibrariesVersions(configurationName: String, metadataFile: File) {
    val versions = mavenRuntimeArtifactViews[configurationName]?.artifacts.orEmpty()
        .mapNotNull { artifact ->
            val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
            if (id.module == "desugar_jdk_libs_configuration") return@mapNotNull null
            "${id.group}:${id.module}" to id.version
        }.toMap()
    val desugaring = mavenRuntimeArtifactViews["coreLibraryDesugaring"]?.artifacts.orEmpty()
        .mapNotNull { artifact ->
            val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
            "${id.group}:${id.module}" to id.version
        }.toMap()
    val root = JsonSlurper().parse(metadataFile) as? MutableMap<*, *>
        ?: error("Invalid AboutLibraries metadata: $metadataFile")
    @Suppress("UNCHECKED_CAST")
    val libraries = root["libraries"] as? List<MutableMap<String, Any?>>
        ?: error("Missing AboutLibraries libraries: $metadataFile")
    libraries.forEach { library ->
        val coordinate = library["uniqueId"] as? String ?: return@forEach
        val version = versions[coordinate] ?: desugaring[coordinate]
        if (version != null) library["artifactVersion"] = version
    }
    metadataFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(root)))
}
tasks.configureEach {
    val configurationName = when (name) {
        "prepareLibraryDefinitionsFxDebug" -> "fxDebugRuntimeClasspath"
        "prepareLibraryDefinitionsFxRelease" -> "fxReleaseRuntimeClasspath"
        else -> null
    }
    if (configurationName != null) {
        doLast {
            reconcileAboutLibrariesVersions(configurationName, aboutLibrariesJson.getValue(configurationName).get().asFile)
        }
    }
}
val verifyMavenLicenseCatalog = tasks.register("verifyMavenLicenseCatalog") {
    group = "verification"
    description = "Verify every resolved Maven runtime module is represented in the offline license catalog"
    dependsOn("prepareLibraryDefinitionsFxDebug", "prepareLibraryDefinitionsFxRelease")
    aboutLibrariesJson.values.forEach { inputs.file(it) }
    val manualMetadata = layout.projectDirectory.dir("licenses/libraries")
    inputs.dir(manualMetadata)
    inputs.dir(rootProject.file("docs/notices/spdx"))
    doLast {
        val standardLicenses = rootProject.file("docs/notices/spdx")
        aboutLibrariesJson.forEach { (configurationName, metadataFile) ->
            val catalog = JsonSlurper().parse(metadataFile.get().asFile) as? Map<*, *>
                ?: error("Invalid AboutLibraries metadata for $configurationName")
            val libraries = catalog["libraries"] as? List<*>
                ?: error("Missing AboutLibraries libraries for $configurationName")
            val byCoordinate = libraries.mapNotNull { item ->
                val library = item as? Map<*, *> ?: return@mapNotNull null
                (library["uniqueId"] as? String)?.takeIf { ':' in it }?.let { it to library }
            }.toMap()
            val runtimeArtifacts = mavenRuntimeArtifactViews[configurationName]?.artifacts.orEmpty()
                .mapNotNull { artifact ->
                    val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                    if (id.module == "desugar_jdk_libs_configuration") return@mapNotNull null
                    Triple("${id.group}:${id.module}", id.version, artifact.file)
                }
            val metadataOnlyAliases = mapOf(
                "androidx.lifecycle:lifecycle-viewmodel" to "androidx.lifecycle:lifecycle-viewmodel-android"
            )
            val missing = runtimeArtifacts.map { it.first }.toSet() - byCoordinate.keys
            val unresolved = missing.filterNot { coordinate ->
                val alias = metadataOnlyAliases[coordinate] ?: return@filterNot false
                if (alias !in byCoordinate) return@filterNot false
                val artifacts = runtimeArtifacts.filter { it.first == coordinate }
                artifacts.isNotEmpty() && artifacts.all { (_, _, file) ->
                    if (!file.name.endsWith(".aar", ignoreCase = true)) return@all false
                    ZipFile(file).use { aar ->
                        val classes = aar.getEntry("classes.jar") ?: return@use true
                        ZipInputStream(aar.getInputStream(classes)).use { jar ->
                            var hasClass = false
                            while (true) {
                                val entry = jar.nextEntry ?: break
                                if (!entry.isDirectory && entry.name.endsWith(".class")) {
                                    hasClass = true
                                    break
                                }
                            }
                            !hasClass
                        }
                    }
                }
            }
            check(unresolved.isEmpty()) {
                "$configurationName has non-empty runtime artifacts missing from AboutLibraries: ${unresolved.sorted()}"
            }
            runtimeArtifacts.forEach { (coordinate, version, _) ->
                val listed = byCoordinate[coordinate]
                    ?: byCoordinate[metadataOnlyAliases[coordinate]]
                    ?: error("No AboutLibraries version entry for $coordinate")
                check(listed["artifactVersion"] == version) {
                    "AboutLibraries version differs for $coordinate: ${listed["artifactVersion"]} != $version"
                }
            }
            libraries.forEach { item ->
                val library = item as? Map<*, *> ?: error("Invalid library entry in $configurationName")
                val uniqueId = library["uniqueId"] as? String ?: error("Library without uniqueId in $configurationName")
                val licenses = library["licenses"] as? List<*> ?: error("Library without licenses: $uniqueId")
                check(licenses.isNotEmpty()) { "Library without a declared license: $uniqueId" }
                licenses.forEach { value ->
                    val id = value as? String ?: error("Invalid license identifier for $uniqueId")
                    check(standardLicenses.resolve("$id.txt").isFile) {
                        "No bundled standard license text for $uniqueId: $id"
                    }
                }
            }
            logger.lifecycle("Verified ${runtimeArtifacts.size} resolved runtime artifacts against ${byCoordinate.size} license entries for $configurationName")
        }

        val resolvedVersions = mavenRuntimeArtifactViews.values.flatMap { it.artifacts }
            .mapNotNull { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
                "${id.group}:${id.module}" to id.version
            }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        manualMetadata.asFile.listFiles().orEmpty().filter { it.extension == "json" }.forEach { file ->
            val custom = JsonSlurper().parse(file) as? Map<*, *>
                ?: error("Invalid manual license metadata: $file")
            val coordinate = custom["uniqueId"] as? String ?: error("Missing uniqueId in $file")
            if (':' in coordinate) {
                val expectedVersion = custom["artifactVersion"] as? String
                    ?: error("Missing artifactVersion in $file")
                check(resolvedVersions[coordinate] == setOf(expectedVersion)) {
                    "Manual license metadata is stale: expected $coordinate:$expectedVersion, resolved=${resolvedVersions[coordinate]}"
                }
            }
        }
    }
}
val packageMavenLicenseNotices = tasks.register("packageMavenLicenseNotices") {
    group = "verification"
    description = "Package original license and notice files from resolved Maven runtime artifacts"
    dependsOn(verifyMavenLicenseCatalog)
    outputs.dir(mavenLicenseAssets)
    doLast {
        val outputRoot = mavenLicenseAssets.get().asFile
        outputRoot.deleteRecursively()
        check(outputRoot.mkdirs()) { "Could not create Maven license output directory" }

        val artifacts = mavenRuntimeArtifactViews.values.flatMap { artifactView -> artifactView.artifacts }
            .filter { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@filter false
                // This is desugaring build metadata, not a library embedded in the application.
                id.module != "desugar_jdk_libs_configuration"
            }.distinctBy { artifact ->
            val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
            "${id.group}:${id.module}:${id.version}:${artifact.file.name}"
        }.sortedBy { artifact -> artifact.id.componentIdentifier.displayName }

        val licenseName = Regex("(?i)^(license|licence|copying|notice|copyright)(?:[._-].*)?$")
        val manifestEntries = mutableListOf<Map<String, String>>()
        val assetHashes = mutableMapOf<String, String>()

        fun safeSegment(value: String) = value.replace(Regex("[^A-Za-z0-9_.+-]"), "_")

        fun collectArchive(
            bytes: ByteArray,
            archivePath: String,
            outputDirectory: File,
            coordinate: String,
            version: String,
            nesting: Int = 0
        ) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val content = archive.readBytes()
                    val basename = entry.name.substringAfterLast('/')
                    if (licenseName.matches(basename) && !basename.endsWith(".class", ignoreCase = true)) {
                        val digest = MessageDigest.getInstance("SHA-256").digest(content)
                            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                        val group = coordinate.substringBefore(':').replace('.', '/')
                        val artifact = safeSegment(coordinate.substringAfter(':'))
                        val relativePath = "$group/$artifact/${safeSegment(version)}/${digest.take(16)}-${safeSegment(basename)}"
                        val previousHash = assetHashes.putIfAbsent(relativePath, digest)
                        check(previousHash == null || previousHash == digest) {
                            "License asset path collision: $relativePath"
                        }
                        if (previousHash == null) {
                            val destination = outputDirectory.resolve(relativePath)
                            check(destination.parentFile.mkdirs() || destination.parentFile.isDirectory)
                            destination.writeBytes(content)
                            manifestEntries += mapOf(
                                "coordinate" to coordinate,
                                "version" to version,
                                "archive" to archivePath,
                                "entry" to entry.name,
                                "asset" to relativePath,
                                "sha256" to digest
                            )
                        }
                    } else if (nesting < 2 && basename.endsWith(".jar", ignoreCase = true)) {
                        collectArchive(
                            content,
                            "$archivePath!/${entry.name}",
                            outputDirectory,
                            coordinate,
                            version,
                            nesting + 1
                        )
                    }
                }
            }
        }

        artifacts.forEach { artifact ->
            val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
            val archive = artifact.file
            if (!archive.isFile || !archive.name.endsWith(".aar", ignoreCase = true) &&
                !archive.name.endsWith(".jar", ignoreCase = true)) return@forEach
            collectArchive(
                archive.readBytes(), archive.name, outputRoot,
                "${id.group}:${id.module}", id.version
            )
        }

        val manifest = mapOf(
            "schemaVersion" to 1,
            "artifacts" to manifestEntries.sortedWith(compareBy({ it["coordinate"] }, { it["version"] }, { it["entry"] }))
        )
        outputRoot.resolve("manifest.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(manifest)))
        logger.lifecycle(
            "Packaged ${manifestEntries.size} original Maven license/notice files from ${artifacts.size} resolved artifacts"
        )
    }
}
configurations.configureEach {
    if (name in setOf("fxDebugRuntimeClasspath", "fxReleaseRuntimeClasspath", "coreLibraryDesugaring")) {
        val artifactView = incoming.artifactView {
            componentFilter { component -> component is ModuleComponentIdentifier }
        }.artifacts
        mavenRuntimeArtifactViews[name] = artifactView
        packageMavenLicenseNotices.configure {
            inputs.files(artifactView.artifactFiles)
        }
    }
}

// Resolve sources through the same repositories and exact component identities as
// the Release runtime. Missing source publications remain explicit in the inventory.
tasks.register("exportReleaseSources") {
    group = "distribution"
    description = "Collect published source JARs and hash the exact Release runtime artifacts"
    val destination = layout.buildDirectory.dir("release-maven-sources")
    outputs.dir(destination)
    outputs.upToDateWhen { false }
    doLast {
        val output = destination.get().asFile
        output.deleteRecursively()
        check(output.mkdirs())
        val runtime = listOf("fxReleaseRuntimeClasspath", "coreLibraryDesugaring")
            .flatMap { mavenRuntimeArtifactViews.getValue(it).artifacts }
        val components = runtime.mapNotNull { it.id.componentIdentifier as? ModuleComponentIdentifier }.toSet()
        val result = dependencies.createArtifactResolutionQuery()
            .forComponents(components)
            .withArtifacts(org.gradle.jvm.JvmLibrary::class.java, org.gradle.language.base.artifact.SourcesArtifact::class.java)
            .execute()
        fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        val sources = result.resolvedComponents.associate { component ->
            component.id to component.getArtifacts(org.gradle.language.base.artifact.SourcesArtifact::class.java)
                .filterIsInstance<org.gradle.api.artifacts.result.ResolvedArtifactResult>()
        }
        val entries = components.sortedBy { it.displayName }.map { id ->
            val directory = "${id.group}/${id.module}/${id.version}"
            val published = sources[id].orEmpty().map { artifact ->
                val target = output.resolve("$directory/${artifact.file.name}")
                target.parentFile.mkdirs()
                artifact.file.copyTo(target, overwrite = true)
                mapOf("file" to target.relativeTo(output).invariantSeparatorsPath, "sha256" to digest(target))
            }
            val binaries = runtime.filter { it.id.componentIdentifier == id }.map { artifact ->
                mapOf("file" to artifact.file.name, "sha256" to digest(artifact.file))
            }.distinct()
            mapOf("coordinate" to "${id.group}:${id.module}:${id.version}",
                "binaries" to binaries, "sources" to published,
                "status" to if (published.isEmpty()) "not-published-or-unresolved" else "collected")
        }
        output.resolve("manifest.json").writeText(JsonOutput.prettyPrint(JsonOutput.toJson(mapOf(
            "formatVersion" to 1, "configuration" to "fxReleaseRuntimeClasspath + coreLibraryDesugaring",
            "components" to entries
        ))))
        logger.lifecycle("Collected published sources for ${entries.count { it["status"] == "collected" }}/${entries.size} Release components")
    }
}

// Git metadata is a small input, so changing Gitlink, HEAD or dirty status invalidates the
// resource task even when file sizes are unchanged. Check upstream every build, keeping
// the reviewed Gitlink as the only source of packaged bytes.
val linceAssets = layout.buildDirectory.dir("generated/lince-assets")
val linceProvenance = layout.buildDirectory.file("lince/source.json")
val validateLinceSource = tasks.register<Exec>("validateLinceSource") {
    outputs.file(linceProvenance)
    outputs.upToDateWhen { false }
    workingDir(rootProject.projectDir)
    commandLine(providers.gradleProperty("pythonExecutable").getOrElse("python3"),
        "tools/lince/check_source.py", "--check-upstream", "--stamp", linceProvenance.get().asFile.absolutePath)
}
val prepareLinceBundle = tasks.register<Exec>("prepareLinceBundle") {
    dependsOn(validateLinceSource)
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.fileTree("rime/rime-lince") { exclude(".git") },
        rootProject.fileTree("rime/android"), rootProject.file("rime/bundle-policy.json"),
        rootProject.fileTree("tools/lince") { include("*.py") },
        rootProject.file("native/rime-sdk.lock.json"))
    inputs.file(linceProvenance)
    outputs.dir(linceAssets)
    commandLine(providers.gradleProperty("pythonExecutable").getOrElse("python3"),
        "tools/lince/bundle.py", "generate", "--output",
        linceAssets.get().dir("bundled/rime-lince").asFile.absolutePath)
}
tasks.matching { it.name.contains("Release") && it.name.startsWith("merge") }.configureEach {
    dependsOn(tasks.named("validateLinceReleaseSource"))
}
tasks.register<Exec>("validateLinceReleaseSource") {
    workingDir(rootProject.projectDir)
    commandLine(providers.gradleProperty("pythonExecutable").getOrElse("python3"),
        "tools/lince/check_source.py", "--release", "--check-upstream")
}

run {
    val noticeAssets = layout.buildDirectory.dir("generated/license-notices")
    val prepareProjectLicenseNotices = tasks.register<Exec>("prepareProjectLicenseNotices") {
        workingDir(rootProject.projectDir)
        inputs.files(rootProject.fileTree("docs"), rootProject.file("LICENSE"),
            rootProject.fileTree("tools/lince") { include("*.py") },
            rootProject.fileTree("tools/stroke-data"),
            rootProject.fileTree("tools/settings-ui-palettes"),
            rootProject.file("native/rime-prelude/LICENSE"),
            rootProject.file("native/rime-sdk.lock.json"), rootProject.file("rime/bundle-policy.json"),
            rootProject.file("rime/rime-lince/others/docs/Credits.md"),
            rootProject.file("rime/rime-lince/others/docs/English-Dictionary.md"),
            rootProject.fileTree("rime/rime-lince/others/docs/licenses"),
            rootProject.file("artwork/material-symbols-LICENSE.txt"),
            rootProject.fileTree("app/src/main/assets/clearurls"),
            rootProject.fileTree("app/src/main/assets/bundled/symbols"))
        outputs.dir(noticeAssets)
        commandLine(providers.gradleProperty("pythonExecutable").getOrElse("python3"),
            "tools/lince/package_notices.py", "generate", noticeAssets.get().asFile.absolutePath)
    }
    val directAssets = layout.buildDirectory.dir("generated/direct-assets")
    val prepareDirectRimeAssets = tasks.register<Sync>("prepareDirectRimeAssets") {
        dependsOn(
            verifyAssistantAssets,
            prepareLinceBundle,
            prepareProjectLicenseNotices,
            rootProject.tasks.named("prepareRimeSdk"),
            packageMavenLicenseNotices
        )
        into(directAssets)
        from(linceAssets)
        from(noticeAssets)
        from("src/main/assets") { include("bundled/themes/LIPiston.json") }
        from("src/main/assets") {
            exclude("usr/**", "descriptor.json", "assistants/rime/**", "bundled/themes/**",
                "bundled/icon_themes/**", "bundled/fonts/**", "bundled/skins/**", "bundled/icon_sources/**")
            exclude("bundled/keyboard_layouts/TextKeyboardLayout.*")
        }
        into("assistants/layout") { from(rootProject.file("docs/assistants/layout")) }
        into("usr/share/rime-data") {
            from(rootProject.file("native/rime-data"))
            from(rootProject.file("native/rime-prelude")) { include("key_bindings.yaml", "punctuation.yaml", "symbols.yaml") }
        }
        into("usr/share/opencc") { from(rootProject.file("native/rime-sdk/opencc/data")) }
        from(rootProject.file("native/rime-sdk/sdk-manifest.json")) {
            into("bundled")
            rename { "rime-sdk-manifest.json" }
        }
        into("bundled/rime-sdk-licenses") { from(rootProject.file("native/rime-sdk/licenses")) }
        into("bundled/maven-licenses") {
            from(mavenLicenseAssets)
        }
        into("bundled/spdx-licenses") {
            from(rootProject.file("docs/notices/spdx")) { include("*.txt") }
        }
        listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64").forEach { abi ->
            into("bundled/rime-sdk-sources/$abi") {
                from(rootProject.file("native/rime-sdk/librime/$abi/share/rime/source-manifest.json"))
            }
        }
    }
    val verifyPackagedLicenseLinks = tasks.register<Exec>("verifyPackagedLicenseLinks") {
        dependsOn(prepareDirectRimeAssets)
        workingDir(rootProject.projectDir)
        commandLine(providers.gradleProperty("pythonExecutable").getOrElse("python3"),
            "tools/lince/package_notices.py", "verify", directAssets.get().asFile.absolutePath)
    }
    android.sourceSets.getByName("main").assets.setSrcDirs(listOf(directAssets))
    tasks.named<DataDescriptorPlugin.DataDescriptorTask>("generateDataDescriptor") {
        dependsOn(verifyPackagedLicenseLinks)
        inputDir.set(directAssets)
        outputFile.set(directAssets.map { it.file("descriptor.json") })
    }
}

generateDataDescriptor {
    // rime-data ships its own copy of opencc data; link it to the shared one
    symlinks.put("usr/share/rime-data/opencc", "usr/share/opencc")
    // 内置布局/主题/符号面板数据只随 APK 分发、由 BundledPresets 在运行时解包到
    // 外部存储，不参与 dataDir 资源同步（避免占用 data 目录且保持清单驱动）。
    // 符号 catalog 由 SymbolCatalogs 直接从 assets 读取，不落盘到 data 目录。
    excludes.addAll(
        listOf(
            "clearurls", // Host-only catalog/licenses; read from APK, never copied to Rime data.
            "assistants", // Native assistant prompts/skills are loaded from APK, outside Rime data.
            "bundled",
            "bundled/keyboard_layouts",
            "bundled/keyboard_layouts/PopupPreset.json",
            "bundled/themes",
            "bundled/icon_themes",
            "bundled/symbols",
            "bundled/symbols/symbols.json",
            "bundled/symbols/emoji.json",
            "bundled/symbols/kaomoji.json"
        )
    )
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    ksp(project(":codegen"))
    implementation(project(":lib:common"))
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.autofill)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.livedata)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.fragment)
    implementation(libs.androidx.navigation.ui)
    implementation(libs.androidx.paging)
    implementation(libs.androidx.preference)
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation(libs.androidx.recyclerview)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // 2.12 requires API 24; keep this app's API 23 support.
    implementation("androidx.work:work-runtime-ktx:2.11.2")
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.room.paging)
    implementation(libs.androidx.startup)
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation(libs.androidx.tracing.ktx)
    // 1.6.0+ snapshots child transitions before resuming them, avoiding mutation crashes.
    implementation(libs.androidx.transition)
    implementation(libs.androidx.viewpager2)
    implementation(libs.material)
    // Fragment 1.7+ is required for seekable predictive-back fragment animators.
    implementation(libs.androidx.fragment)
    implementation(libs.arrow.core)
    implementation(libs.arrow.functions)
    implementation(libs.imagecropper)
    implementation(libs.flexbox)
    implementation(libs.dependency)
    implementation(libs.timber)
    implementation(libs.splitties.bitflags)
    implementation(libs.splitties.dimensions)
    implementation(libs.splitties.resources)
    implementation(libs.splitties.views.dsl)
    implementation(libs.splitties.views.dsl.appcompat)
    implementation(libs.splitties.views.dsl.constraintlayout)
    implementation(libs.splitties.views.dsl.coordinatorlayout)
    implementation(libs.splitties.views.dsl.recyclerview)
    implementation(libs.splitties.views.recyclerview)
    implementation(libs.aboutlibraries.core)
    implementation(libs.zxing.core)
    implementation(libs.zxing.embedded)
    implementation(libs.xz)
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.yaml:snakeyaml:2.7")
    implementation(libs.androidsvg)
    testImplementation(libs.junit)
    testImplementation("org.robolectric:robolectric:4.17")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("androidx.work:work-testing:2.11.2")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.lifecycle.testing)
    androidTestImplementation(libs.junit)
}

configurations {
    all {
        // remove unwanted splitties libraries...
        exclude(group = "com.louiscad.splitties", module = "splitties-appctx")
        exclude(group = "com.louiscad.splitties", module = "splitties-systemservices")
    }
}
