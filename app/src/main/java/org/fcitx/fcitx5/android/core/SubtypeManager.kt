/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2023 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.core

import android.os.Build
import android.view.inputmethod.InputMethodSubtype
import android.view.inputmethod.InputMethodSubtype.InputMethodSubtypeBuilder
import androidx.annotation.RequiresApi
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.inputMethodManager
import java.util.concurrent.Executors

object SubtypeManager {

    private const val MODE_KEYBOARD = "keyboard"

    private const val IM_KEYBOARD = "keyboard-us"

    // syncWith() runs on the engine owner and on Dispatchers.Default (ButtonAction,
    // StatusAreaWindow), while subtypeOf() can be read from anywhere. Publish a fresh map
    // instead of clearing and refilling a shared one.
    @Volatile
    private var knownSubtypes: Map<String, InputMethodSubtype> = emptyMap()

    // The two IMMS calls are one pair: interleaved with another syncWith they would leave the
    // enabled hash codes describing a different subtype list than the registered one. They are
    // binder calls, though, so holding a lock across them would make the engine owner wait for a
    // pair that a Dispatchers.Default caller is still sending. One dedicated thread keeps them in
    // submission order without blocking any caller.
    private val systemCalls = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SubtypeManager-System").apply { isDaemon = true }
    }

    fun subtypeOf(inputMethod: String): InputMethodSubtype? {
        return knownSubtypes[inputMethod]
    }

    fun inputMethodOf(subtype: InputMethodSubtype): String {
        return subtype.extraValue.ifEmpty { IM_KEYBOARD }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun syncWith(inputMethods: Array<InputMethodEntry>) {
        val size = inputMethods.size
        val subtypes = arrayOfNulls<InputMethodSubtype>(size)
        val hashCodes = IntArray(size)
        val next = HashMap<String, InputMethodSubtype>(size)
        inputMethods.forEachIndexed { i, im ->
            val subtype = InputMethodSubtypeBuilder()
                .setSubtypeId(im.uniqueName.hashCode())
                .setSubtypeExtraValue(im.uniqueName)
                .setSubtypeNameOverride(im.displayName)
                .setSubtypeMode(MODE_KEYBOARD)
                .setIsAsciiCapable(im.uniqueName == IM_KEYBOARD)
                .build()
            val hashCode = subtype.hashCode()
            subtypes[i] = subtype
            hashCodes[i] = hashCode
            next[im.uniqueName] = subtype
        }
        knownSubtypes = next
        val imm = appContext.inputMethodManager
        val imiId = InputMethodUtil.componentName
        systemCalls.execute {
            // although this method has been marked as deprecated,
            // dynamic subtypes have to be "registered" before they can be "enabled"
            @Suppress("DEPRECATION")
            imm.setAdditionalInputMethodSubtypes(imiId, subtypes)
            imm.setExplicitlyEnabledInputMethodSubtypes(imiId, hashCodes)
        }
    }
}
