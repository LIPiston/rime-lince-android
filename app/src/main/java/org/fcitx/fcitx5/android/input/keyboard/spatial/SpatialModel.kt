/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import java.util.Collections
import kotlin.math.abs
import kotlin.math.sqrt

enum class SpatialSide { NONE, LEFT, RIGHT }
enum class SpatialOrientation { PORTRAIT, LANDSCAPE }
enum class SpatialLayoutVariant { DOCKED, SPLIT }
enum class SpatialOneHandMode { OFF, LEFT, RIGHT }

/** Identifies a physical instance, including a duplicated split-layout letter. */
data class SpatialKeyId(
    val row: Int,
    val column: Int,
    val side: SpatialSide = SpatialSide.NONE,
    val occurrence: Int = 0,
) {
    init {
        require(row in 0..31 && column in 0..511 && occurrence in 0..31)
    }
}

/** The caller supplies an opaque layout digest, never a layout name or editor identity. */
data class SpatialProfileKey(
    val orientation: SpatialOrientation,
    val layoutVariant: SpatialLayoutVariant,
    val oneHandMode: SpatialOneHandMode,
    val floating: Boolean,
    val layoutFingerprint: String,
) {
    init {
        require(layoutFingerprint.length in 16..64 && layoutFingerprint.all { it in '0'..'9' || it in 'a'..'f' })
    }
}

enum class SpatialSampleStrength { STRONG, WEAK }

/** Detached normalized evidence; raw input, absolute coordinates and text are deliberately absent. */
data class SpatialSample(
    val profile: SpatialProfileKey,
    val geometryEpoch: Long,
    val sourceKeyId: SpatialKeyId,
    val targetKeyId: SpatialKeyId,
    val residualX: Float,
    val residualY: Float,
    val neighborIds: List<SpatialKeyId>,
    val strength: SpatialSampleStrength = SpatialSampleStrength.WEAK,
)

data class SpatialOffset(val dx: Float, val dy: Float) {
    companion object { val ZERO = SpatialOffset(0f, 0f) }
}

/**
 * Caller-confined aggregate model. Update on the existing owner; publish detached copies if another
 * thread needs a model. No geometry is invented here, and no persistence or native calls occur here.
 */
class SpatialModel(val config: Config = Config()) {
    data class Config(
        val strongAlpha: Float = 0.01f,
        /** Legacy rate retained for source compatibility; WEAK updates are driven by [effectiveWindow]. */
        val weakAlpha: Float = 0.002f,
        val minimumSamples: Long = 30,
        val maxProfiles: Int = 16,
        val maxKeysPerProfile: Int = 128,
        val maxConfusionsPerKey: Int = 8,
        val maxConfusionCount: Int = 65_535,
        val maxSampleCount: Long = 1_000_000,
        /** STRONG is a mis-tap correction; by default it only updates source confusion counts. */
        val strongUpdatesOffset: Boolean = false,
        /** Uniform-weight tap window that drives the count-based WEAK running mean. */
        val effectiveWindow: Long = 800,
    ) {
        init {
            require(strongAlpha.isFinite() && strongAlpha > 0f && strongAlpha <= 1f)
            require(weakAlpha.isFinite() && weakAlpha > 0f && weakAlpha <= 1f)
            require(minimumSamples in 1..maxSampleCount && maxSampleCount <= 1_000_000)
            require(maxProfiles in 1..16 && maxKeysPerProfile in 1..128)
            require(maxConfusionsPerKey in 1..8 && maxConfusionCount in 1..65_535)
            require(effectiveWindow in 1..maxSampleCount)
        }
    }

    data class KeyState(
        val dx: Float = 0f,
        val dy: Float = 0f,
        val count: Long = 0,
        val confusionCounts: Map<SpatialKeyId, Int> = emptyMap(),
    ) {
        internal val offset = SpatialOffset(dx, dy)
    }

    /** Only this aggregate representation is accepted by the store. */
    data class Record(val profile: SpatialProfileKey, val keyId: SpatialKeyId, val state: KeyState)

    private var profiles = LinkedHashMap<SpatialProfileKey, LinkedHashMap<SpatialKeyId, KeyState>>()
    var version: Long = 0
        private set

    fun state(profile: SpatialProfileKey, keyId: SpatialKeyId): KeyState =
        profiles[profile]?.get(keyId) ?: KeyState()

    fun isActive(profile: SpatialProfileKey, keyId: SpatialKeyId): Boolean =
        (profiles[profile]?.get(keyId)?.count ?: 0) >= config.minimumSamples

    fun offset(profile: SpatialProfileKey, keyId: SpatialKeyId): SpatialOffset {
        val state = profiles[profile]?.get(keyId) ?: return SpatialOffset.ZERO
        return if (state.count >= config.minimumSamples) state.offset else SpatialOffset.ZERO
    }

    fun confusionCount(profile: SpatialProfileKey, sourceKeyId: SpatialKeyId, targetKeyId: SpatialKeyId): Int =
        profiles[profile]?.get(sourceKeyId)?.confusionCounts?.get(targetKeyId) ?: 0

    /**
     * Empirical Bayes shrinkage toward the weighted mean of [clusterKeys] using w = sample count.
     * Returns zero when the cluster has no valid samples or [priorWeight] is not positive and finite.
     */
    fun offsetWithShrinkage(
        profile: SpatialProfileKey,
        keyId: SpatialKeyId,
        clusterKeys: Collection<SpatialKeyId>,
        priorWeight: Float = 15f,
    ): SpatialOffset {
        if (!priorWeight.isFinite() || priorWeight <= 0f) return SpatialOffset.ZERO
        val keys = profiles[profile] ?: return SpatialOffset.ZERO
        var totalCount = 0L
        var weightedX = 0.0
        var weightedY = 0.0
        for (clusterKey in clusterKeys.distinct()) {
            val state = keys[clusterKey] ?: continue
            if (state.count <= 0L) continue
            totalCount += state.count
            weightedX += state.count.toDouble() * state.dx
            weightedY += state.count.toDouble() * state.dy
        }
        if (totalCount <= 0L) return SpatialOffset.ZERO
        val clusterDx = (weightedX / totalCount).toFloat()
        val clusterDy = (weightedY / totalCount).toFloat()
        val own = keys[keyId]
        val ownCount = own?.count ?: 0L
        val ownDx = own?.dx ?: 0f
        val ownDy = own?.dy ?: 0f
        val denominator = ownCount.toDouble() + priorWeight.toDouble()
        val dx = ((ownCount.toDouble() * ownDx + priorWeight.toDouble() * clusterDx) / denominator).toFloat()
        val dy = ((ownCount.toDouble() * ownDy + priorWeight.toDouble() * clusterDy) / denominator).toFloat()
        return clampedOffset(dx, dy)
    }

    fun update(sample: SpatialSample, currentGeometryEpoch: Long): Boolean {
        if (sample.geometryEpoch < 0 || sample.geometryEpoch != currentGeometryEpoch ||
            !validResidual(sample.residualX, sample.residualY) ||
            (sample.sourceKeyId != sample.targetKeyId && sample.targetKeyId !in sample.neighborIds)
        ) return false
        val confusionOnly = sample.strength == SpatialSampleStrength.STRONG && !config.strongUpdatesOffset
        if (confusionOnly && sample.sourceKeyId == sample.targetKeyId) return false
        val previous = profiles[sample.profile]
        if (previous == null && profiles.size >= config.maxProfiles) return false
        val requiredKeys = if (confusionOnly) setOf(sample.sourceKeyId) else setOf(sample.sourceKeyId, sample.targetKeyId)
        val extraKeys = requiredKeys.count { previous?.containsKey(it) != true }
        if ((previous?.size ?: 0) + extraKeys > config.maxKeysPerProfile) return false
        if (confusionOnly) {
            val source = previous?.get(sample.sourceKeyId) ?: KeyState()
            val counts = LinkedHashMap(source.confusionCounts)
            if (sample.targetKeyId !in counts && counts.size >= config.maxConfusionsPerKey) return false
            counts[sample.targetKeyId] = ((counts[sample.targetKeyId] ?: 0) + 1).coerceAtMost(config.maxConfusionCount)
            val keys = previous ?: LinkedHashMap<SpatialKeyId, KeyState>().also { profiles[sample.profile] = it }
            keys[sample.sourceKeyId] = source.copy(confusionCounts = frozen(counts))
            advanceVersion()
            return true
        }
        val keys = previous ?: LinkedHashMap<SpatialKeyId, KeyState>().also { profiles[sample.profile] = it }
        val old = keys[sample.targetKeyId] ?: KeyState()
        val alpha = if (sample.strength == SpatialSampleStrength.STRONG) config.strongAlpha
            else 1f / minOf(old.count + 1L, config.effectiveWindow).toFloat()
        val offset = clampedOffset(old.dx + alpha * (sample.residualX - old.dx), old.dy + alpha * (sample.residualY - old.dy))
        keys[sample.targetKeyId] = old.copy(dx = offset.dx, dy = offset.dy,
            count = (old.count + 1).coerceAtMost(config.maxSampleCount))
        if (sample.sourceKeyId != sample.targetKeyId) {
            val source = keys[sample.sourceKeyId] ?: KeyState()
            val counts = LinkedHashMap(source.confusionCounts)
            if (sample.targetKeyId in counts || counts.size < config.maxConfusionsPerKey) {
                counts[sample.targetKeyId] = ((counts[sample.targetKeyId] ?: 0) + 1).coerceAtMost(config.maxConfusionCount)
            }
            keys[sample.sourceKeyId] = source.copy(confusionCounts = frozen(counts))
        }
        advanceVersion()
        return true
    }

    /** A detached publication: neither consumers nor IO can mutate the owner model. */
    fun detachedCopy(): SpatialModel = SpatialModel(config).also { copy ->
        check(copy.replaceRecords(records()))
        copy.version = version
    }

    fun records(): List<Record> = profiles.flatMap { (profile, keys) ->
        keys.map { (key, state) -> Record(profile, key, state.copy(confusionCounts = frozen(state.confusionCounts))) }
    }

    /** Validate the entire snapshot before changing any live aggregates. */
    fun replaceRecords(records: List<Record>): Boolean {
        if (records.size > config.maxProfiles * config.maxKeysPerProfile) return false
        val replacement = LinkedHashMap<SpatialProfileKey, LinkedHashMap<SpatialKeyId, KeyState>>()
        for (record in records) {
            val state = record.state
            if (!state.dx.isFinite() || !state.dy.isFinite() ||
                abs(state.dx) > MAX_AXIS_OFFSET || abs(state.dy) > MAX_AXIS_OFFSET ||
                state.dx * state.dx + state.dy * state.dy > MAX_VECTOR_OFFSET * MAX_VECTOR_OFFSET + 0.000001f ||
                state.count !in 0..config.maxSampleCount ||
                (state.count == 0L && (state.dx != 0f || state.dy != 0f)) ||
                state.confusionCounts.size > config.maxConfusionsPerKey ||
                state.confusionCounts.any { (key, count) -> key == record.keyId || count !in 1..config.maxConfusionCount }
            ) return false
            val keys = replacement.getOrPut(record.profile) { LinkedHashMap() }
            if (replacement.size > config.maxProfiles || keys.size >= config.maxKeysPerProfile || record.keyId in keys) return false
            keys[record.keyId] = state.copy(confusionCounts = frozen(state.confusionCounts))
        }
        profiles = replacement
        advanceVersion()
        return true
    }

    fun clear(profile: SpatialProfileKey? = null) {
        if (profile == null) profiles.clear() else profiles.remove(profile)
        advanceVersion()
    }

    private fun advanceVersion() { version = if (version == Long.MAX_VALUE) 1 else version + 1 }

    companion object {
        const val MAX_AXIS_OFFSET = 0.20f
        const val MAX_VECTOR_OFFSET = 0.25f
        const val MAX_RESIDUAL = 0.75f
        fun validResidual(x: Float, y: Float): Boolean =
            x.isFinite() && y.isFinite() && abs(x) <= MAX_RESIDUAL && abs(y) <= MAX_RESIDUAL

        private fun clampedOffset(rawX: Float, rawY: Float): SpatialOffset {
            var dx = rawX.coerceIn(-MAX_AXIS_OFFSET, MAX_AXIS_OFFSET)
            var dy = rawY.coerceIn(-MAX_AXIS_OFFSET, MAX_AXIS_OFFSET)
            val length = sqrt(dx * dx + dy * dy)
            if (length > MAX_VECTOR_OFFSET) {
                val scale = MAX_VECTOR_OFFSET / length
                dx *= scale
                dy *= scale
            }
            return SpatialOffset(dx, dy)
        }

        private fun frozen(source: Map<SpatialKeyId, Int>): Map<SpatialKeyId, Int> =
            Collections.unmodifiableMap(LinkedHashMap(source))
    }
}
