/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class T9CalculatorKeyTest {
    @Test fun asciiKeysRemainUnchanged() {
        for (key in "+-*/%^().!,=") assertEquals(key, t9CalculatorKey(key.toString()))
    }

    @Test fun calculatorRowsNormalizeToWanxiangSyntax() {
        val examples = mapOf(
            "（12−5）×3" to "(12-5)*3",
            "100÷（5＋5）" to "100/(5+5)",
            "－12．5＋3" to "-12.5+3",
            "（8－2）＾2" to "(8-2)^2",
            "7％3" to "7%3",
            "5！" to "5!",
            "（27，3）" to "(27,3)",
            "10＝＝10" to "10==10",
            "1＊2／3" to "1*2/3"
        )
        for ((typed, expected) in examples) {
            val actual = typed.map { if (it.isDigit()) it else t9CalculatorKey(it.toString()) }.joinToString("")
            assertEquals(typed, expected, actual)
        }
    }

    @Test fun digitsLettersAndWholeRowsAreNotCalculatorKeys() {
        for (row in listOf("V", "v", "A", "0", "9", "KP_0", "()", "++", "==", "……", "🙂", "")) {
            assertNull(row, t9CalculatorKey(row))
        }
    }
}
