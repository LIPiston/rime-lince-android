/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.android.build.api.variant.FilterConfiguration.FilterType
import com.mikepenz.aboutlibraries.plugin.AboutLibrariesExtension
import org.gradle.api.Project
import org.gradle.api.plugins.BasePluginExtension
import org.gradle.kotlin.dsl.configure

/**
 * The prototype of an Android Application
 *
 * - Configure dependency for [DataDescriptorPlugin] task (If have)
 * - Provide default configuration for `android {...}`
 * - Add desugar JDK libs
 */
@Suppress("unused")
class AndroidAppConventionPlugin : AndroidBaseConventionPlugin() {

    override fun apply(target: Project) {
        target.pluginManager.apply(target.libs.plugins.android.application.get().pluginId)

        super.apply(target)

        target.extensions.configure<ApplicationExtension> {
            defaultConfig {
                targetSdk = Versions.targetSdk
                versionCode = Versions.calculateVersionCode()
                versionName = target.buildVersionName
            }
            buildTypes {
                release {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    signingConfig = signingConfigs.fromProjectEnv(target)
                    proguardFile(getDefaultProguardFile("proguard-android-optimize.txt"))
                }
                debug {
                    applicationIdSuffix = ".debug"
                }
                all {
                    // remove META-INF/version-control-info.textproto
                    @Suppress("UnstableApiUsage")
                    vcsInfo.include = false
                }
            }
            compileOptions {
                isCoreLibraryDesugaringEnabled = true
            }
        }

        target.extensions.configure<ApplicationExtension> {
            dependenciesInfo {
                includeInApk = false
                includeInBundle = false
            }
            packaging {
                resources {
                    excludes += setOf(
                        "/META-INF/*.version",
                        "/META-INF/*.kotlin_module",  // cannot be excluded actually
                        "/META-INF/androidx/**",
                        "/DebugProbesKt.bin",
                        "/kotlin-tooling-metadata.json",
                        // Commons Compress brings these name-matching rules transitively;
                        // the app does not use the corresponding Commons Codec algorithms.
                        "/org/apache/commons/codec/language/bm/**",
                        "/org/apache/commons/codec/language/dmrules.txt"
                    )
                }
            }
        }

        target.extensions.configure<ApplicationAndroidComponentsExtension> {
            onVariants { v ->
                val applicationId = target.extensions.getByType(ApplicationExtension::class.java)
                    .defaultConfig.applicationId ?: error("Application ID must be configured for APK naming")
                val buildType = v.buildType ?: error("Build type must be configured for APK naming")
                val versionName = variantVersionName(buildType, target.buildVersionName, target.buildCommitHash)
                v.outputs.forEach { output ->
                    val abi = output.filters.find { it.filterType == FilterType.ABI }?.identifier
                    output.versionName.set(versionName)
                    output.outputFileName.set(variantApkFileName(applicationId, versionName, abi, buildType))
                }

                // Add dependency relationships for data descriptor task
                val variantName = v.name.capitalized()
                // Evaluation should be delayed as we need be able to see other tasks
                target.afterEvaluate {
                    tasks.findByName(DataDescriptorPlugin.TASK)?.also {
                        tasks.findByName("merge${variantName}Assets")?.dependsOn(it)
                        tasks.findByName("lintVitalAnalyze${variantName}")?.dependsOn(it)
                        tasks.matching { task -> task.name in setOf(
                            "lintAnalyze${variantName}",
                            "lintAnalyze${variantName}AndroidTest",
                            "lintAnalyze${variantName}UnitTest",
                            "generate${variantName}LintVitalReportModel",
                            "generate${variantName}LintReportModel",
                            "generate${variantName}AndroidTestLintModel",
                            "generate${variantName}UnitTestLintModel"
                        ) }.configureEach { dependsOn(it) }
                    }
                }
            }
            finalizeDsl {
                // applicationId is not set upon apply
                it.defaultConfig {
                    // https://www.norio.be/blog/archivesBaseName-removed-from-gradle9.html
                    target.extensions.configure<BasePluginExtension> {
                        archivesName.set("$applicationId-$versionName")
                    }
                }
            }
        }

        target.pluginManager.apply(target.libs.plugins.aboutlibraries.get().pluginId)

        target.configure<AboutLibrariesExtension> {
            collect {
                configPath.set(target.file("licenses").takeIf { it.exists() })
                fetchRemoteLicense.set(false)
                fetchRemoteFunding.set(false)
                includePlatform.set(false)
            }
            export {
                excludeFields.set(
                    setOf("generated", "funding", "content")
                )
            }
            license {
                strictMode.set(com.mikepenz.aboutlibraries.plugin.StrictMode.FAIL)
                allowedLicenses.addAll(
                    "0BSD",
                    "Apache-2.0",
                    "BSD-2-Clause",
                    "BSD-3-Clause",
                    "GPL-2.0-only WITH Classpath-exception-2.0",
                    "LGPL-2.1-or-later",
                    "LGPL-3.0-only",
                    "MIT",
                    "MPL-2.0",
                    "WTFPL"
                )
            }
        }

        target.dependencies.add("coreLibraryDesugaring", target.libs.android.desugarJDKLibs)
    }

}
