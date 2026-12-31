/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keep both first access to the bundled prior and spelling search off the native owner. */
internal class PinyinCorrectionSearch(
    openPrior: () -> InputStream,
    onUnavailable: (Exception) -> Unit,
) {
    private val prior by lazy {
        try {
            openPrior().use { PinyinCorrectionPrior.read(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onUnavailable(error)
            null
        }
    }

    suspend fun rankedVariants(
        raw: String,
        schema: String,
        layout: CorrectionKeyLayout? = null,
        allowDoublePinyinLengthEdits: Boolean = false,
        tapResiduals: List<TapResidual>? = null,
        diagonalSlope: Double = PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
        maxEdits: Int = PinyinCorrection.MAX_EDITS,
        maxFullVariants: Int = PinyinCorrection.MAX_FULL_PINYIN_VARIANTS,
        priorInDp: Boolean = false,
        priorWeight: Double = CorrectionVariantPolicy.PRIOR_WEIGHT,
    ) = withContext(Dispatchers.Default) {
        val table = if (schema == "lince") prior else null
        ensureActive()
        PinyinCorrection.rankedVariants(
            raw, schema, table, layout, allowDoublePinyinLengthEdits, tapResiduals,
            diagonalSlope, maxEdits, maxFullVariants, priorInDp, priorWeight,
        ) { ensureActive() }
    }
}
