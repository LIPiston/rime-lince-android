/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.lang.ref.WeakReference

/** Weak registrations whose backing collection cannot be structurally changed by GC. */
internal class JsTextProcessingControllerRegistry<T : Any> {
    private val lock = Any()
    private val references = ArrayList<WeakReference<T>>()

    fun register(controller: T) = register(WeakReference(controller))

    /** Snapshot also compacts cleared references while holding the registry lock. */
    fun snapshot(): List<T> = synchronized(lock) {
        val live = ArrayList<T>(references.size)
        val iterator = references.iterator()
        while (iterator.hasNext()) {
            val controller = iterator.next().get()
            if (controller == null) iterator.remove() else live += controller
        }
        live
    }

    internal fun register(reference: WeakReference<T>) = synchronized(lock) {
        val controller = reference.get() ?: return@synchronized
        val iterator = references.iterator()
        var alreadyRegistered = false
        while (iterator.hasNext()) {
            val current = iterator.next().get()
            if (current == null) iterator.remove()
            else if (current === controller) alreadyRegistered = true
        }
        if (!alreadyRegistered) references += reference
    }
}
