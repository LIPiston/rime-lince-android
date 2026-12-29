/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

internal data class SpatialSessionIdentity(
    val generation: Long,
    val inputEpoch: Long,
    val policyRevision: Long,
    val consentToken: Long,
)

/**
 * Issued only by the existing owner after checking editor sensitivity, NO_PERSONALIZED_LEARNING,
 * live private_mode/_no_learning, unlock state and explicit spatial-learning consent. This immutable
 * value is not an alternative engine gate; consumers also compare it with the current identity.
 */
internal data class SpatialLearningPermit(
    val allowed: Boolean,
    val generation: Long,
    val inputEpoch: Long,
    val policyRevision: Long,
    val consentToken: Long,
) {
    fun matches(generation: Long, inputEpoch: Long, policyRevision: Long, consentToken: Long): Boolean =
        allowed && generation > 0 && inputEpoch >= 0 && policyRevision >= 0 && consentToken > 0 &&
            this.generation == generation && this.inputEpoch == inputEpoch &&
            this.policyRevision == policyRevision && this.consentToken == consentToken

    fun matches(identity: SpatialSessionIdentity): Boolean =
        matches(identity.generation, identity.inputEpoch, identity.policyRevision, identity.consentToken)

    companion object {
        val DENIED = SpatialLearningPermit(false, -1, -1, -1, -1)
    }
}
