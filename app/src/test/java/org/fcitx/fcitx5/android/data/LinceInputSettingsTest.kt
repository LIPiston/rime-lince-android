/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import org.junit.Assert.*
import org.junit.Test

class LinceInputSettingsTest {
    private val source = """
        schema:
          name: test
        speller:
          algebra:
            - erase/^hm$/
            - derive/^([jqxy])u/${'$'}1v/
            - xform/iu${'$'}/Ⓠ/
            - abbrev/^([a-z]).+${'$'}/${'$'}1/
        grammar:
          collocation_penalty: -7
        translator:
          enable_correction: true
    """.trimIndent()
    private val custom = """
        # Keep unrelated user settings.
        patch:
          menu/page_size: 7
          grammar/collocation_penalty: -3
          grammar/language: user-custom-language
          translator/max_homophones: 12
    """.trimIndent()

    private fun document(text: String = custom) = LinceInputSettings.Document("lince", source, text)
    private fun effectiveValue(text: String, path: String): String? = WanxiangYaml().let { yaml ->
        val effective = yaml.literalView(yaml.document(source), yaml.document(text))
        yaml.get(effective, path)?.let(yaml::text)
    }

    @Test fun fuzzyDirectionsAreIndependentAndRunBeforeDoublePinyinTransforms() {
        val forward = LinceInputSettings.groups.getValue("initials").first()
        val reverse = LinceInputSettings.groups.getValue("initials")[1]
        val afterForward = document().toggle(forward, true)
        val enabled = document(afterForward)
        assertTrue(enabled.enabled(forward))
        assertFalse(enabled.enabled(reverse))
        val rules = enabled.run { LinceInputSettings.groups.getValue("initials").mapNotNull { rule ->
            if (enabled.enabled(rule)) rule.algebra else null
        } }
        assertEquals(listOf(forward.algebra), rules)
        assertTrue(afterForward.contains("menu/page_size: 7"))
        assertTrue(afterForward.contains("translator/max_homophones: 12"))

        val disabled = document(afterForward).toggle(forward, false)
        val finalDocument = document(disabled)
        assertFalse(finalDocument.enabled(forward))
        assertTrue(disabled.contains("erase/^hm$/"))
        assertTrue(disabled.contains("abbrev/^([a-z]).+"))
        assertTrue(disabled.contains("grammar/collocation_penalty: -3"))
    }

    @Test fun upgradeRebuildsOnlyKnownRulesOnTopOfNewSource() {
        val rule = LinceInputSettings.groups.getValue("initials").first()
        val old = document(document().toggle(rule, true))
        val next = "speller: {algebra: ['erase/^new$/']}\n"
        val updated = requireNotNull(document(old.model(true)).settingsAfterUpgrade(next))
        val migrated = LinceInputSettings.Document("lince", next, updated)
        assertTrue(migrated.enabled(rule))
        assertTrue(migrated.modelEnabled())
        assertTrue(updated.contains("erase/^new$/"))
        assertFalse(updated.contains("erase/^hm$/"))
        assertFalse(updated.contains("page_size"))
        assertEquals(updated, migrated.settingsAfterUpgrade(next))
    }

    @Test fun everyPinnedFuzzyGroupHasStableSchemaRules() {
        assertEquals(setOf("initials", "finals", "syllables", "legacy"), LinceInputSettings.groups.keys)
        assertEquals(10, LinceInputSettings.groups.getValue("initials").size)
        assertEquals(19, LinceInputSettings.groups.getValue("finals").size)
        assertEquals(6, LinceInputSettings.groups.getValue("syllables").size)
        assertEquals(3, LinceInputSettings.groups.getValue("legacy").size)
        assertEquals(LinceInputSettings.schemas.keys.toSet(), setOf("lince", "double_pinyin",
            "double_pinyin_flypy", "double_pinyin_shoudao"))
    }

    @Test fun modelTogglePreservesExistingCustomAndSourceParametersAndSmartCorrection() {
        val original = document()
        val baseline = original.captureModelBaseline()
        val enabledText = original.model(true)
        val enabled = document(enabledText)
        assertTrue(enabled.modelEnabled())
        assertEquals("qwen-zh-hans", effectiveValue(enabledText, "grammar/language"))
        assertFalse(enabledText.contains("user-custom-language"))
        assertEquals("-14", effectiveValue(enabledText, "grammar/collocation_penalty"))
        assertEquals("8", effectiveValue(enabledText, "translator/max_homophones"))
        assertEquals("true", effectiveValue(enabledText, "translator/enable_correction"))
        assertEquals("6", effectiveValue(enabledText, "grammar/collocation_max_length"))
        assertEquals("false", effectiveValue(enabledText, "translator/contextual_suggestions"))

        val disabledText = enabled.model(false, baseline)
        val disabled = document(disabledText)
        assertFalse(disabled.modelEnabled())
        assertEquals("user-custom-language", effectiveValue(disabledText, "grammar/language"))
        assertEquals("-3", effectiveValue(disabledText, "grammar/collocation_penalty"))
        assertEquals("12", effectiveValue(disabledText, "translator/max_homophones"))
        assertEquals("true", effectiveValue(disabledText, "translator/enable_correction"))
        assertNull(effectiveValue(disabledText, "grammar/collocation_max_length"))
        assertNull(effectiveValue(disabledText, "translator/contextual_suggestions"))

        val withoutSavedBaseline = document(enabledText).model(false)
        assertFalse(document(withoutSavedBaseline).modelEnabled())
        assertEquals("6", effectiveValue(withoutSavedBaseline, "grammar/collocation_max_length"))
        assertEquals("false", effectiveValue(withoutSavedBaseline, "translator/contextual_suggestions"))
    }

    @Test fun modelToggleUsesAbsoluteTargetsAndRepeatedReadbackDoesNotInvertThem() {
        val original = document()
        val baseline = original.captureModelBaseline()
        val enabled = original.model(true, baseline)
        val enabledAgain = document(enabled).model(true, baseline)
        assertTrue(document(enabledAgain).modelEnabled())
        assertEquals("qwen-zh-hans", effectiveValue(enabledAgain, "grammar/language"))

        val disabled = document(enabledAgain).model(false, baseline)
        val disabledAgain = document(disabled).model(false, baseline)
        assertFalse(document(disabledAgain).modelEnabled())
        assertEquals("user-custom-language", effectiveValue(disabledAgain, "grammar/language"))
        assertEquals("-3", effectiveValue(disabledAgain, "grammar/collocation_penalty"))
    }

    @Test fun switchingFromManagedOctagramToQwenKeepsTheOriginalRestorePoint() {
        val baseline = document().captureModelBaseline()
        val legacyText = document().model(true).replace("qwen-zh-hans", "zh-hans-t-essay-bgw")
        val legacy = document(legacyText)
        assertFalse(legacy.modelEnabled())
        val restorePoint = legacy.captureModelBaseline(baseline)
        assertEquals(baseline, restorePoint)
        val qwen = legacy.model(true)
        assertTrue(document(qwen).modelEnabled())
        val disabled = document(qwen).model(false, restorePoint)
        assertEquals("user-custom-language", effectiveValue(disabled, "grammar/language"))
        assertEquals("-3", effectiveValue(disabled, "grammar/collocation_penalty"))
        assertEquals("12", effectiveValue(disabled, "translator/max_homophones"))
    }

    @Test fun switchingAnUnmanagedModelRestoresItAndIgnoresUnrelatedStaleBaseline() {
        val restorePoint = document().captureModelBaseline(mapOf("grammar/language" to "stale-model"))
        val enabled = document().model(true)
        val disabled = document(enabled).model(false, restorePoint)
        assertEquals("user-custom-language", effectiveValue(disabled, "grammar/language"))
        val edited = WanxiangYaml().let { yaml ->
            val root = yaml.document(enabled)
            val patch = yaml.member(root, "patch") as org.yaml.snakeyaml.nodes.MappingNode
            yaml.put(patch, "grammar/rear_penalty", yaml.scalar(-30))
            yaml.dump(root)
        }
        val disabledAfterEdit = document(edited).model(false, restorePoint)
        assertEquals("-30", effectiveValue(disabledAfterEdit, "grammar/rear_penalty"))
    }

    @Test fun allRulesCanBeToggledWithoutChangingTheSelectedSchema() {
        for ((section, rules) in LinceInputSettings.groups) {
            for (rule in rules) {
                val edited = document().toggle(rule, true)
                assertTrue("$section/${rule.id}", document(edited).enabled(rule))
                assertEquals("lince", document(edited).schema)
            }
        }
    }
}
