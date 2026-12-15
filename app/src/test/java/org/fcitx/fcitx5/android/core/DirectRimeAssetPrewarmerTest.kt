/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DirectRimeAssetPrewarmerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun file(dir: File, name: String, bytes: Int): File =
        File(dir, name).apply { parentFile?.mkdirs(); writeBytes(ByteArray(bytes)) }

    @Test
    fun largestAssetIsOfferedTheBudgetFirst() {
        val profile = temporaryFolder.newFolder("user")
        val shared = temporaryFolder.newFolder("shared")
        val model = file(profile, "wanxiang-lts-zh-hans.gram", 4_000)
        val table = file(profile, "build/wanxiang.table.bin", 500)
        val prism = file(profile, "build/wanxiang.prism.bin", 300)

        val ordered = DirectRimeAssetPrewarmer.resolveCandidates(
            DirectRimeAssetPrewarmer.Assets(
                profile,
                shared,
                arrayOf("build/wanxiang.table.bin", "build/wanxiang.prism.bin", "wanxiang-lts-zh-hans.gram")
            )
        )

        assertEquals(listOf(model, table, prism), ordered)
    }

    @Test
    fun profileFileWinsOverSharedAndMissingPathsSortLast() {
        val profile = temporaryFolder.newFolder("user")
        val shared = temporaryFolder.newFolder("shared")
        val local = file(profile, "build/wanxiang.table.bin", 100)
        file(shared, "build/wanxiang.table.bin", 9_000)
        val sharedOnly = file(shared, "build/other.table.bin", 200)

        val ordered = DirectRimeAssetPrewarmer.resolveCandidates(
            DirectRimeAssetPrewarmer.Assets(
                profile,
                shared,
                arrayOf("build/wanxiang.table.bin", "build/other.table.bin", "build/missing.table.bin")
            )
        )

        assertEquals(listOf(sharedOnly, local, File(shared, "build/missing.table.bin")), ordered)
    }

    @Test
    fun duplicatedPathsAreReadOnce() {
        val profile = temporaryFolder.newFolder("user")
        val shared = temporaryFolder.newFolder("shared")
        val table = file(profile, "build/wanxiang.table.bin", 100)

        val ordered = DirectRimeAssetPrewarmer.resolveCandidates(
            DirectRimeAssetPrewarmer.Assets(
                profile,
                shared,
                arrayOf("build/wanxiang.table.bin", "build/wanxiang.table.bin")
            )
        )

        assertEquals(listOf(table), ordered)
    }
}
