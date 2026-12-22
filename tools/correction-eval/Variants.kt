/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/** Host-only adapter: execute the production spelling search without Android. */
fun main(args: Array<String>) {
    val prior = args.singleOrNull()?.let { java.io.File(it).inputStream().use(PinyinCorrectionPrior::read) }
    generateSequence(::readlnOrNull).forEach { raw ->
        val started = System.nanoTime()
        val variants = PinyinCorrection.rankedVariants(raw, "lince", prior)
        println("RAW\t$raw\t${(System.nanoTime() - started) / 1e6}")
        variants.forEach { println("VAR\t${it.input}\t${it.editCost}") }
        println("END")
    }
}
