/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/** Frontend spelling edits. The active schema, not a hardcoded double-pinyin table, decodes them. */
internal object PinyinCorrection {
    const val DELAY_MS = 180L
    const val MAX_VARIANTS = 96
    private val schemas = setOf(
        "lince", "double_pinyin", "double_pinyin_abc", "double_pinyin_mspy",
        "double_pinyin_sogou", "double_pinyin_flypy", "double_pinyin_ziguang", "double_pinyin_jiajia",
    )
    fun supports(schema: String) = schema in schemas

    // Standard QWERTY fallback, including the semicolon used by several double-pinyin schemes.
    private val positions = buildMap {
        listOf("qwertyuiop", "asdfghjkl;", "zxcvbnm").forEachIndexed { row, keys ->
            keys.forEachIndexed { column, key -> put(key, (column + row * 0.5) to row) }
        }
    }
    private fun distance(a: Char, b: Char): Double {
        val p = positions[a] ?: return Double.POSITIVE_INFINITY
        val q = positions[b] ?: return Double.POSITIVE_INFINITY
        return (p.first - q.first) * (p.first - q.first) + (p.second - q.second) * (p.second - q.second) * 1.5
    }

    fun variants(raw: String, schema: String): List<String> {
        if (!supports(schema) || raw.length !in (if (schema == "lince") 3 else 2)..24 || raw.any { it !in 'a'..'z' && it != '\'' && it != ';' } ||
            raw.first() == '\'' || raw.last() == '\'' || "''" in raw) return emptyList()
        val double = schema != "lince"
        val semicolon = schema in setOf("double_pinyin_mspy", "double_pinyin_sogou", "double_pinyin_ziguang")
        if (!semicolon && ';' in raw) return emptyList()
        val alphabet = if (semicolon) "abcdefghijklmnopqrstuvwxyz;" else "abcdefghijklmnopqrstuvwxyz"
        val edits = mutableMapOf<String, Double>()
        fun add(value: String, cost: Double) {
            if (value == raw || value.length !in 2..25) return
            // Keep explicit syllable boundaries. For double pinyin only complete pairs are queried.
            if (double && value.split('\'').any { it.isEmpty() || it.length % 2 != 0 }) return
            if (!double && !value.split('\'').all(::fullSpelling)) return
            edits[value] = minOf(edits[value] ?: Double.POSITIVE_INFINITY, cost)
        }
        for (i in raw.indices) {
            val c = raw[i]
            if (c == '\'') continue
            val duplicate = raw.getOrNull(i - 1) == c || raw.getOrNull(i + 1) == c
            add(raw.removeRange(i, i + 1), if (duplicate) 0.8 else 3.0)
            val next = raw.getOrNull(i + 1)
            if (next != null && next in alphabet && next != c) {
                add(raw.take(i) + next + c + raw.drop(i + 2), 1.0)
            }
            for (replacement in alphabet) {
                val d = distance(c, replacement)
                if (replacement != c && d <= 2.0) add(raw.take(i) + replacement + raw.drop(i + 1), 1.2 + d)
            }
        }
        for (i in 0..raw.length) for (c in alphabet) {
            add(raw.take(i) + c + raw.drop(i), if (raw.getOrNull(i - 1) == c || raw.getOrNull(i) == c) 1.4 else 3.5)
        }
        return edits.entries.sortedWith(compareBy({ it.value }, { it.key })).take(MAX_VARIANTS).map { it.key }
    }

    private fun fullSpelling(text: String): Boolean {
        if (text.isEmpty()) return false
        val reachable = BooleanArray(text.length + 1).apply { this[0] = true }
        for (end in 1..text.length) {
            for (start in maxOf(0, end - 6) until end) {
                if (reachable[start] && text.substring(start, end) in syllables) {
                    reachable[end] = true
                    break
                }
            }
        }
        return reachable.last()
    }

    // Standard Mandarin spellings; v represents ü. These only prune full-pinyin probes.
    private val syllables = ("""
        a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
        ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
        da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er
        fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
        ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
        ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
        la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve lue
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve nue
        o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru ruan rui run ruo
        sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo
        ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
        ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
        za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
    """).trim().split(Regex("\\s+")).toSet()
}
