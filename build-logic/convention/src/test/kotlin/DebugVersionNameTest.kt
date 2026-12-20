/* SPDX-License-Identifier: LGPL-2.1-or-later */
import org.junit.Assert.assertEquals
import org.junit.Test

class DebugVersionNameTest {
    private val commit = "c7c9b0b53734407ef180965f7edbc236e1eea44f"
    private val releaseVersion = "0.2.0-rc.1"
    private val applicationId = "io.github.lipiston.rimelince"

    @Test fun debugVersionUsesShortCommitAndReleaseKeepsConfiguredVersion() {
        assertEquals("c7c9b0b53", variantVersionName("debug", releaseVersion, commit))
        assertEquals(releaseVersion, variantVersionName("release", releaseVersion, commit))
    }

    @Test fun apkNamesUseVariantVersionAndKeepAbiAndBuildType() {
        assertEquals(
            "io.github.lipiston.rimelince-c7c9b0b53-arm64-v8a-debug.apk",
            variantApkFileName(applicationId, variantVersionName("debug", releaseVersion, commit), "arm64-v8a", "debug")
        )
        assertEquals(
            "io.github.lipiston.rimelince-0.2.0-rc.1-arm64-v8a-release.apk",
            variantApkFileName(applicationId, variantVersionName("release", releaseVersion, commit), "arm64-v8a", "release")
        )
    }
}
