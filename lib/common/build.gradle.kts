plugins {
    id("org.fcitx.fcitx5.android.lib-convention")
    `maven-publish`
    alias(libs.plugins.gitVersion)
}

android {
    namespace = "org.fcitx.fcitx5.android.lib.common"

    buildFeatures {
        aidl = true
    }
    publishing {
        singleVariant("release")
    }
}

val gitVersion = extra["gitVersion"] as groovy.lang.Closure<*>
version = gitVersion()

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = "org.fcitx.fcitx5.android.lib"
            artifactId = "common"
            pom {
                licenses {
                    license {
                        name.set("LGPL-2.1-or-later")
                        url.set("https://spdx.org/licenses/LGPL-2.1-or-later.html")
                    }
                }
            }
            afterEvaluate {
                from(components["release"])
            }
        }
    }
}
