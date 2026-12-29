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
    val strength: SpatialSampleStrength = SpatialSampleStrength.STRONG,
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
        val weakAlpha: Float = 0.002f,
        val minimumSamples: Long = 30,
        val maxProfiles: Int = 16,
        val maxKeysPerProfile: Int = 128,
        val maxConfusionsPerKey: Int = 8,
        val maxConfusionCount: Int = 65_535,
        val maxSampleCount: Long = 1_000_000,
    ) {
        init {
            require(strongAlpha.isFinite() && strongAlpha > 0f && strongAlpha <= 1f)
            require(weakAlpha.isFinite() && weakAlpha > 0f && weakAlpha <= 1f)
            require(minimumSamples in 1..maxSampleCount && maxSampleCount <= 1_000_000)
            require(maxProfiles in 1..16 && maxKeysPerProfile in 1..128)
            require(maxConfusionsPerKey in 1..8 && maxConfusionCount in 1..65_535)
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

    fun update(sample: SpatialSample, currentGeometryEpoch: Long): Boolean {
        if (sample.geometryEpoch < 0 || sample.geometryEpoch != currentGeometryEpoch ||
            !validResidual(sample.residualX, sample.residualY) ||
            (sample.sourceKeyId != sample.targetKeyId && sample.targetKeyId !in sample.neighborIds)
        ) return false
        val previous = profiles[sample.profile]
        if (previous == null && profiles.size >= config.maxProfiles) return false
        val extraKeys = setOf(sample.sourceKeyId, sample.targetKeyId).count { previous?.containsKey(it) != true }
        if ((previous?.size ?: 0) + extraKeys > config.maxKeysPerProfile) return false
        val keys = previous ?: LinkedHashMap<SpatialKeyId, KeyState>().also { profiles[sample.profile] = it }
        val old = keys[sample.targetKeyId] ?: KeyState()
        val alpha = if (sample.strength == SpatialSampleStrength.STRONG) config.strongAlpha else config.weakAlpha
        var dx = (old.dx + alpha * (sample.residualX - old.dx)).coerceIn(-MAX_AXIS_OFFSET, MAX_AXIS_OFFSET)
        var dy = (old.dy + alpha * (sample.residualY - old.dy)).coerceIn(-MAX_AXIS_OFFSET, MAX_AXIS_OFFSET)
        val length = sqrt(dx * dx + dy * dy)
        if (length > MAX_VECTOR_OFFSET) {
            val scale = MAX_VECTOR_OFFSET / length
            dx *= scale
            dy *= scale
        }
        keys[sample.targetKeyId] = old.copy(dx = dx, dy = dy, count = (old.count + 1).coerceAtMost(config.maxSampleCount))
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

        private fun frozen(source: Map<SpatialKeyId, Int>): Map<SpatialKeyId, Int> =
            Collections.unmodifiableMap(LinkedHashMap(source))
    }
}
