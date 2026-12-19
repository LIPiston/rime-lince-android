/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.os.Looper
import android.os.MessageQueue
import android.view.View

/** Prepare detached UI a step at a time, after a frame and pending main-thread work. */
internal class InputViewPreloader(
    private val view: View,
    private val tasks: List<() -> Unit>,
    private val canPreload: () -> Boolean
) {
    private var nextTask = 0
    private var scheduled = false
    private var cancelled = false
    private var idleQueue: MessageQueue? = null

    private val idleHandler = MessageQueue.IdleHandler {
        idleQueue = null
        scheduled = false
        if (!cancelled && canPreload()) {
            tasks[nextTask++]()
            start()
        }
        false
    }

    private val afterFrame = Runnable {
        if (!cancelled && canPreload()) {
            Looper.myQueue().also {
                idleQueue = it
                it.addIdleHandler(idleHandler)
            }
        } else {
            scheduled = false
        }
    }

    fun start() {
        if (cancelled || scheduled || nextTask == tasks.size) return
        scheduled = true
        view.postOnAnimation(afterFrame)
    }

    fun pause() {
        view.removeCallbacks(afterFrame)
        idleQueue?.removeIdleHandler(idleHandler)
        idleQueue = null
        scheduled = false
    }

    fun cancel() {
        pause()
        cancelled = true
    }
}
