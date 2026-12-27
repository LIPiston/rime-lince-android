/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode

/** Rules from the pinned Lince schema, applied before each scheme's double-pinyin conversion. */
internal object LinceInputSettings {
    val schemas = linkedMapOf("lince" to "猞猁全拼", "double_pinyin" to "自然码双拼",
        "double_pinyin_flypy" to "小鹤双拼", "double_pinyin_shoudao" to "首道双拼")
    const val MODEL = "qwen-zh-hans"
    const val MODEL_FILE = "$MODEL.gram"
    const val MODEL_SIZE = 21_443_628L
    const val MODEL_SHA256 = "a8f3b5ca80dd1754b103bb760b24472a022bf45bc6d2f5f3f9bd60c1726ab173"
    const val MODEL_URL = "https://raw.githubusercontent.com/LufsX/rime/01f2125a13f0d8feb22c2582d2e2582c133ba320/$MODEL_FILE"
    private const val LEGACY_MODEL = "zh-hans-t-essay-bgw"
    const val NOTICE = "bundled/project-licenses/long-sentence-model/NOTICE.md"
    val MODEL_TASK_ID = java.util.UUID.nameUUIDFromBytes("rime-lince:$MODEL".toByteArray()).toString()
    data class Rule(val id: String, val title: String, val algebra: String)
    val groups: Map<String, List<Rule>> = linkedMapOf(
        "initials" to listOf(
            Rule("zh_z", "zh / ch / sh → z / c / s", "derive/^([zcs])h/$1/"),
            Rule("z_zh", "z / c / s → zh / ch / sh", "derive/^([zcs])([^h])/$1h$2/"),
            Rule("l_n", "l → n", "derive/^l/n/"), Rule("n_l", "n → l", "derive/^n/l/"),
            Rule("f_h", "f → h", "derive/^f/h/"), Rule("h_f", "h → f", "derive/^h/f/"),
            Rule("l_r", "l → r", "derive/^l/r/"), Rule("r_l", "r → l", "derive/^r/l/"),
            Rule("g_k", "g → k", "derive/^g/k/"), Rule("k_g", "k → g", "derive/^k/g/")),
        "finals" to listOf("ang" to "an", "eng" to "en", "in" to "ing", "ian" to "iang",
            "uan" to "uang", "ai" to "an", "ong" to "un", "iong" to "un", "ong" to "eng")
            .flatMap { (a, b) -> listOf(a to b, b to a) }
            .plus("ong" to "on").map { (a, b) -> Rule("${a}_$b", "$a → $b", "derive/$a$/$b/") },
        "syllables" to listOf("fei" to "hui", "hu" to "fu", "wang" to "huang")
            .flatMap { (a, b) -> listOf(a to b, b to a) }
            .map { (a, b) -> Rule("${a}_$b", "$a → $b", "derive/^$a$/$b/") },
        "legacy" to listOf("un" to "uen", "ui" to "uei", "iu" to "iou")
            .map { (a, b) -> Rule("${a}_$b", "$a → $b", "derive/$a$/$b/") }
    )
    // Recommended parameters from helper.ps1 in the pinned rime-lince resource commit.
    private val modelNumbers = linkedMapOf("grammar/collocation_max_length" to 6,
        "grammar/collocation_min_length" to 3, "grammar/collocation_penalty" to -14,
        "grammar/non_collocation_penalty" to -6, "grammar/weak_collocation_penalty" to -100,
        "grammar/rear_penalty" to -20, "translator/max_homophones" to 8, "translator/max_homographs" to 8)
    private val modelPaths = modelNumbers.keys + listOf("grammar/language", "translator/contextual_suggestions")
    private const val MODEL_RESTORE_DEFAULTS = "lince_android_model_restore_defaults"

    class Document internal constructor(val schema: String, sourceText: String, customText: String) {
        private val yaml = WanxiangYaml()
        private val source = yaml.document(sourceText)
        private val custom = yaml.document(customText)
        private val patch = (yaml.member(custom, "patch") ?: yaml.mapping().also { yaml.put(custom, "patch", it) }) as? MappingNode
            ?: error("custom 的 patch 必须为映射")
        init {
            require(custom.value.none { yaml.key(it.keyNode).startsWith("__") } &&
                patch.value.none { yaml.key(it.keyNode).startsWith("__") }) { "配置包含引用，请先通过方案文件管理编辑" }
        }
        private val effective get() = yaml.literalView(source, custom)
        private fun algebra(): List<String> {
            val list = yaml.get(effective, "speller/algebra") as? SequenceNode ?: error("方案没有可编辑的拼写列表")
            return list.value.map { (it as? ScalarNode)?.value ?: error("拼写包含引用，无法安全编辑") }
                .also { require(it.none { rule -> rule.startsWith("__") }) }
        }
        private fun editableRules(node: org.yaml.snakeyaml.nodes.Node?): List<String>? {
            val list = node as? SequenceNode ?: return null
            return list.value.map {
                val rule = (it as? ScalarNode)?.value ?: return null
                if (rule.startsWith("__")) return null
                rule
            }
        }

        // A toggle prepends known rules and leaves all unrelated source rules in order.
        private fun migratedRules(next: Document): List<String>? {
            val edited = editableRules(yaml.member(patch, "speller/algebra")) ?: return null
            val old = editableRules(yaml.get(source, "speller/algebra")) ?: return null
            val known = groups.values.flatten().map { it.algebra }.toSet()
            val added = edited.filter { it in known && it !in old }.distinct()
            val removed = old.filter { it in known && it !in edited }
            if (added.isEmpty() && removed.isEmpty()) return null
            if (edited.filterNot { it in known } != old.filterNot { it in known }) return null
            val fresh = editableRules(next.yaml.get(next.source, "speller/algebra")) ?: return null
            return added + fresh.filterNot { it in added || it in removed }
        }

        fun settingsAfterUpgrade(newSource: String): String? {
            val next = Document(schema, newSource, "patch: {}\n")
            val rules = migratedRules(next)
            if (rules != null) next.set("speller/algebra", next.yaml.sequence(rules.map(next.yaml::string)))
            return when {
                modelEnabled() -> next.modelAfterUpgrade()
                rules != null -> next.yaml.dump(next.custom)
                else -> null
            }
        }

        fun enabled(rule: Rule) = rule.algebra in algebra()
        fun modelEnabled() = (yaml.get(effective, "grammar/language") as? ScalarNode)?.value == MODEL
        fun captureModelBaseline(savedBaseline: Map<String, String?>? = null): Map<String, String?> {
            val language = (yaml.get(effective, "grammar/language") as? ScalarNode)?.value
            // Retain the original restore point when switching an app-managed Octagram model to Qwen.
            if (savedBaseline != null && language in setOf(MODEL, LEGACY_MODEL)) return savedBaseline
            return modelPaths.associateWith { path -> yaml.get(effective, path)?.let(yaml::dump) }
        }
        private fun set(path: String, value: org.yaml.snakeyaml.nodes.Node?) {
            yaml.removePatchOverride(patch, path, source)
            if (value != null) yaml.put(patch, path, value)
        }
        fun toggle(rule: Rule, enabled: Boolean): String {
            require(groups.values.flatten().contains(rule))
            val rules = algebra().filterNot { it == rule.algebra }
            set("speller/algebra", yaml.sequence((if (enabled) listOf(rule.algebra) + rules else rules).map(yaml::string)))
            return yaml.dump(custom)
        }
        /** Upgrades discard old custom values, including the restore point in app preferences. */
        fun modelAfterUpgrade(): String {
            yaml.put(custom, MODEL_RESTORE_DEFAULTS, yaml.scalar(true))
            return model(true)
        }
        fun model(enabled: Boolean, baseline: Map<String, String?>? = null): String {
            if (enabled) {
                modelNumbers.forEach { (path, value) ->
                    set(path, yaml.scalar(value))
                }
                set("grammar/language", yaml.string(MODEL))
                set("translator/contextual_suggestions", yaml.scalar(false))
            } else {
                val restore = if (yaml.boolean(yaml.member(custom, MODEL_RESTORE_DEFAULTS))) emptyMap() else baseline
                modelNumbers.forEach { (path, value) ->
                    val current = yaml.get(effective, path) as? ScalarNode
                    if (restore != null && current?.value == value.toString())
                        set(path, restore[path]?.let(yaml::parse))
                }
                val contextValue = (yaml.get(effective, "translator/contextual_suggestions") as? ScalarNode)?.value
                if (restore != null && contextValue == "false")
                    set("translator/contextual_suggestions",
                        restore["translator/contextual_suggestions"]?.let(yaml::parse))
                if ((yaml.get(effective, "grammar/language") as? ScalarNode)?.value == MODEL) {
                    if (restore != null) set("grammar/language", restore["grammar/language"]?.let(yaml::parse))
                    else set("grammar/language", null)
                }
                yaml.put(custom, MODEL_RESTORE_DEFAULTS, null)
            }
            return yaml.dump(custom)
        }
    }
    fun document(snapshot: RimeAssistantFiles.Snapshot, schema: String): Document {
        require(schema in schemas)
        return Document(schema, snapshot.files["$schema.schema.yaml"]?.content ?: error("当前目录没有此方案"),
            snapshot.files["$schema.custom.yaml"]?.content ?: "patch: {}\n")
    }
}
