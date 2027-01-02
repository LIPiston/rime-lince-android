/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import java.util.Collections
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** All coordinates share the caller's current View coordinate space; no display geometry is used. */
internal data class KeyHitGeometry(
    val keyId: SpatialKeyId,
    val character: Char?,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val participatesInLetterCompetition: Boolean,
    val neighborIds: List<SpatialKeyId> = emptyList(),
) {
    init {
        require(centerX.isFinite() && centerY.isFinite() && width.isFinite() && height.isFinite())
        require(width > 0f && height > 0f)
        require((centerX - width / 2).isFinite() && (centerX + width / 2).isFinite())
        require((centerY - height / 2).isFinite() && (centerY + height / 2).isFinite())
        require(neighborIds.size <= 8 && keyId !in neighborIds && neighborIds.distinct().size == neighborIds.size)
    }

    val isLetter: Boolean get() = participatesInLetterCompetition && character != null && character in 'a'..'z'

    internal fun contains(x: Float, y: Float): Boolean =
        x >= centerX - width / 2 && x < centerX + width / 2 &&
            y >= centerY - height / 2 && y < centerY + height / 2
}

enum class SpatialDecisionSource { BASELINE, SPATIAL, SPATIAL_WITH_PRIOR }
internal data class SpatialHitDecision(
    val keyId: SpatialKeyId?,
    val character: Char?,
    val modelVersion: Long,
    val decisionSource: SpatialDecisionSource = SpatialDecisionSource.BASELINE,
)

/** Construct once per real geometry epoch, outside ACTION_DOWN. */
internal class SpatialHitResolver(geometries: List<KeyHitGeometry>, val config: Config = Config()) {
    data class Config(
        val boundaryBand: Float = 0.15f,
        val centerLock: Float = 0.20f,
        val minimumScoreDifference: Float = 0.025f,
        val letterPriorBonus: Float = 0.02f,
        val maximumGap: Float = 0.12f,
        val confusionBonus: Float = 0.03f,
        val confusionSaturation: Int = 8,
    ) {
        init {
            require(boundaryBand.isFinite() && boundaryBand in 0f..0.25f)
            require(centerLock.isFinite() && centerLock in 0f..0.30f)
            require(minimumScoreDifference.isFinite() && minimumScoreDifference > 0f)
            require(letterPriorBonus.isFinite() && letterPriorBonus in 0f..0.03f)
            require(maximumGap.isFinite() && maximumGap in 0f..0.15f)
            require(confusionBonus.isFinite() && confusionBonus in 0f..0.03f)
            require(confusionSaturation in 1..64)
        }
    }

    private val keys: Map<SpatialKeyId, KeyHitGeometry>
    init {
        require(geometries.size <= 512 && geometries.map { it.keyId }.distinct().size == geometries.size)
        keys = geometries.associate { geometry ->
            geometry.keyId to geometry.copy(neighborIds = Collections.unmodifiableList(ArrayList(geometry.neighborIds)))
        }
    }

    fun geometry(keyId: SpatialKeyId?): KeyHitGeometry? = keys[keyId]

    fun baseline(keyId: SpatialKeyId?, modelVersion: Long): SpatialHitDecision =
        SpatialHitDecision(keyId, keys[keyId]?.character, modelVersion)

    /**
     * [baselineKeyId] is authoritative: null gaps, function keys and expanded outer margins keep their
     * original behavior. A fresh prior is only a small bonus, never an alphabet filter.
     */
    fun resolve(
        profile: SpatialProfileKey,
        model: SpatialModel,
        baselineKeyId: SpatialKeyId?,
        x: Float,
        y: Float,
        nextValidLetterMask: Int = 0,
        priorRevision: Long = -1,
        currentRevision: Long = -1,
    ): SpatialHitDecision {
        val baseline = baseline(baselineKeyId, model.version)
        val base = keys[baselineKeyId] ?: return baseline
        if (!x.isFinite() || !y.isFinite() || !base.isLetter || !base.contains(x, y) || !model.isActive(profile, base.keyId)) return baseline
        val localX = abs((x - base.centerX) / base.width)
        val localY = abs((y - base.centerY) / base.height)
        if ((localX <= config.centerLock && localY <= config.centerLock) ||
            max(localX, localY) < 0.5f - config.boundaryBand
        ) return baseline
        val mask = if (currentRevision >= 0 && priorRevision == currentRevision &&
            nextValidLetterMask and VALID_LETTERS.inv() == 0
        ) nextValidLetterMask else 0
        val baseOffset = model.offset(profile, base.keyId)
        val baseScore = score(base, baseOffset, x, y) - bonus(base.character, mask)
        var bestScore = baseScore
        var best: KeyHitGeometry? = null
        for (id in base.neighborIds) {
            val candidate = keys[id] ?: continue
            if (!candidate.isLetter || !model.isActive(profile, id) || !nearSharedBoundary(base, candidate, x, y)) continue
            val offset = model.offset(profile, id)
            val confusions = model.confusionCount(profile, base.keyId, id)
            // Unshifted layouts need learned confusion evidence before a neighbor can compete.
            if (baseOffset.dx == 0f && baseOffset.dy == 0f &&
                offset.dx == 0f && offset.dy == 0f && confusions == 0
            ) continue
            val confusionPrior = config.confusionBonus *
                min(confusions, config.confusionSaturation).toFloat() / config.confusionSaturation
            val score = score(candidate, offset, x, y) - bonus(candidate.character, mask) - confusionPrior
            if (score < bestScore) {
                best = candidate
                bestScore = score
            }
        }
        val target = best ?: return baseline
        if (baseScore - bestScore < config.minimumScoreDifference) return baseline
        return SpatialHitDecision(target.keyId, target.character, model.version,
            if (mask == 0) SpatialDecisionSource.SPATIAL else SpatialDecisionSource.SPATIAL_WITH_PRIOR)
    }

    private fun score(key: KeyHitGeometry, offset: SpatialOffset, x: Float, y: Float): Float {
        val dx = (x - key.centerX) / key.width - offset.dx
        val dy = (y - key.centerY) / key.height - offset.dy
        return dx * dx + dy * dy
    }

    private fun bonus(letter: Char?, mask: Int): Float =
        if (letter != null && mask != 0 && mask and (1 shl (letter - 'a')) != 0) config.letterPriorBonus else 0f

    private fun nearSharedBoundary(a: KeyHitGeometry, b: KeyHitGeometry, x: Float, y: Float): Boolean {
        val gapX = abs(a.centerX - b.centerX) - (a.width + b.width) / 2
        val gapY = abs(a.centerY - b.centerY) - (a.height + b.height) / 2
        if (gapX > config.maximumGap * min(a.width, b.width) || gapY > config.maximumGap * min(a.height, b.height)) return false
        return abs((x - b.centerX) / b.width) <= 0.5f + config.boundaryBand &&
            abs((y - b.centerY) / b.height) <= 0.5f + config.boundaryBand
    }

    companion object { const val VALID_LETTERS: Int = (1 shl 26) - 1 }
}
