/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.directrime

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Disposable lab sandbox, production generated schemas and this APK's locked SDK. */
class CompactLayoutsSdkTest {
    @Test fun productionCompactSchemasDeployAndType(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profile = File(requireNotNull(InstrumentationRegistry.getArguments().getString("compactProfile")) {
            "Generate tools/lince/compact_sdk_fixture.py and pass -e compactProfile <zip>"
        })
        try {
            assertTrue("Production compact schemas must deploy", RimeRuntime.deploy(context, profile = { profile.inputStream() }))
            val generation = RimeRuntime.newGeneration()
            var state = RimeRuntime.begin(context, generation, "compact.sdk")!!
            suspend fun type(schema: String, code: String, candidate: String) {
                state = RimeRuntime.action(state, 0)!!
                state = RimeRuntime.action(state, 3, value = schema)!!
                assertEquals(schema, state.schema)
                // Saved prediction or ASCII options must not affect the encoding check.
                state = RimeRuntime.action(state, 8, value = "prediction", index = 0)!!
                state = RimeRuntime.action(state, 8, value = "ascii_mode", index = 0)!!
                for (c in code) {
                    state = RimeRuntime.key(generation, c.code)!!
                    assertTrue("$schema $code unexpectedly committed ${state.commit}", state.commit.isEmpty())
                }
                assertTrue("$schema $code: ${state.candidates.contentToString()}", candidate in state.candidates)
            }
            for ((schema, code) in listOf(
                "lince_14" to "BUGAO", "lince_9" to "64426",
                "double_pinyin_14" to "BUGJ",
                "double_pinyin_flypy_14" to "BUGC"
            )) {
                type(schema, code, "你好")
                state = RimeRuntime.key(generation, 0xff08)!! // BackSpace
                assertTrue("Backspace must preserve the unfinished composition", state.commit.isEmpty() && state.preedit.isNotEmpty())
                state = RimeRuntime.key(generation, code.last().code)!!
                assertTrue("你好" in state.candidates)
                val index = state.candidates.indexOf("你好")
                state = RimeRuntime.action(state, 1, index)!!
                assertEquals("你好", state.commit)
            }
            type("lince_14", "nUGao", "你好") // merged and exact letters in one syllable
            type("lince_14", "ZU'AB", "西安") // explicit syllable delimiter
            type("lince_9", "64", "你")
            assertTrue("Nine-key needs literal syllable tabs: ${state.tabs.contentToString()}", "ni" in state.tabs)
            state = RimeRuntime.action(state, 4, state.tabs.indexOf("ni"))!!
            assertTrue(state.commit.isEmpty())
            assertTrue("你" in state.candidates)
            state = RimeRuntime.action(state, 0)!!
            RimeRuntime.end(generation)
        } finally {
            assertTrue(RimeRuntime.deploy(context, smoke = true))
        }
    }
}
