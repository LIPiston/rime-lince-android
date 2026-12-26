/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/**
 * Immutable catalog of explicitly licensed optional on-device neural reranker models.
 *
 * Model binaries are NOT bundled in the APK and NOT stored in the `rime-lince` resource
 * submodule. They are installed on demand into `noBackupFilesDir/neural-rerank/<id>/`
 * after strict byte-size and SHA-256 verification.
 *
 * Official immutable Release assets are hosted in `LIPiston/chinese-ime-tiny-rerank`.
 */
internal object NeuralRerankModelCatalog {

    const val RELEASE_TAG = "v1.0.0"
    const val RELEASE_BASE_URL =
        "https://github.com/LIPiston/chinese-ime-tiny-rerank/releases/download/$RELEASE_TAG"

    data class ModelSpec(
        val id: String,
        val displayName: String,
        val license: String,
        val sourceRepo: String,
        val zipFileName: String,
        val zipBytes: Long,
        val zipSha256: String,
        val modelBytes: Long,
        val modelSha256: String,
        val vocabBytes: Long,
        val vocabSha256: String,
        val defaultMargin: Float,
        val recommendedThreads: Int,
        val downloadUrl: String = "",
    )

    val BGE_SMALL_ZH = ModelSpec(
        id = "bge-small-zh-v15",
        displayName = "BAAI/bge-small-zh-v1.5（推荐 · MIT · 12.9 MB）",
        license = "MIT",
        sourceRepo = "https://huggingface.co/BAAI/bge-small-zh-v1.5",
        zipFileName = "bge-small-zh-v15-v1.zip",
        zipBytes = 13_557_120L,
        zipSha256 = "d1c8aaa667753229b1d95cb5fdbfb370881b340a7a4193a425485a1d721e822d",
        modelBytes = 16_025_051L,
        modelSha256 = "cbc6fce40b47e9c08600a61024748ed9ff30af88e059b6957760115345290d9c",
        vocabBytes = 21_808L,
        vocabSha256 = "79996a129ce4a666c93003baaa6a90585f7fa6961987c5b40947d9dac3b955eb",
        defaultMargin = 2.0f,
        recommendedThreads = 2,
        downloadUrl = "$RELEASE_BASE_URL/bge-small-zh-v15-v1.zip",
    )

    val MINIRBT_H256 = ModelSpec(
        id = "minirbt-h256",
        displayName = "hfl/minirbt-h256（极低功耗 · Apache-2.0 · 9.7 MB）",
        license = "Apache-2.0",
        sourceRepo = "https://huggingface.co/hfl/minirbt-h256",
        zipFileName = "minirbt-h256-v1.zip",
        zipBytes = 10_140_456L,
        zipSha256 = "a6c1ad6b4cabeea5b68124e164d8935192c346fa03148eafe5b2c39fba78b8ed",
        modelBytes = 11_251_564L,
        modelSha256 = "873d257c6468647f6b8976a866a2ae2a09a0af02d3398b766e1f44c550e48036",
        vocabBytes = 21_808L,
        vocabSha256 = "79996a129ce4a666c93003baaa6a90585f7fa6961987c5b40947d9dac3b955eb",
        defaultMargin = 2.0f,
        recommendedThreads = 1,
        downloadUrl = "$RELEASE_BASE_URL/minirbt-h256-v1.zip",
    )

    val ALL: List<ModelSpec> = listOf(BGE_SMALL_ZH, MINIRBT_H256)

    const val DEFAULT_MODEL_ID: String = "bge-small-zh-v15"

    fun byId(id: String?): ModelSpec = ALL.firstOrNull { it.id == id } ?: BGE_SMALL_ZH

    fun byZipSha256(sha256: String): ModelSpec? =
        ALL.firstOrNull { it.zipSha256.equals(sha256, ignoreCase = true) }

    fun byModelSha256(sha256: String): ModelSpec? =
        ALL.firstOrNull { it.modelSha256.equals(sha256, ignoreCase = true) }
}
