/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.wm

import android.view.View
import android.widget.FrameLayout
import androidx.transition.Transition
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.must
import org.mechdancer.dependency.minusAssign
import org.mechdancer.dependency.plusAssign
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import timber.log.Timber

class InputWindowManager : UniqueViewComponent<InputWindowManager, FrameLayout>(InputWindowManager::class),
    InputBroadcastReceiver {

    private val context by manager.context()
    private val broadcaster: InputBroadcaster by manager.must()
    private lateinit var scope: DynamicScope

    private val essentialWindows = mutableMapOf<EssentialWindow.Key, Pair<InputWindow, View?>>()

    private var currentWindow: InputWindow? = null
    private var currentView: View? = null

    var onWindowChanged: ((InputWindow) -> Unit)? = null

    private val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private fun prepareAnimation(
        exitAnimation: Transition?,
        enterAnimation: Transition?,
        remove: View,
        add: View,
        candidateExpandTransition: Boolean = false
    ) {
        if (disableAnimation || (exitAnimation == null && enterAnimation == null)) {
            TransitionManager.endTransitions(view)
            return
        }
        enterAnimation?.addTarget(add)
        exitAnimation?.addTarget(remove)
        val oldRemoveLayer = remove.layerType
        val oldAddLayer = add.layerType
        var layersRestored = false
        fun restoreLayers() {
            if (layersRestored) return
            layersRestored = true
            remove.setLayerType(oldRemoveLayer, null)
            add.setLayerType(oldAddLayer, null)
        }
        // Promote both transitioning windows to GPU hardware layers so Fade blends
        // two cached textures instead of allocating full-screen offscreen alpha layers
        // for every shadowed key/candidate child on every frame.
        if (candidateExpandTransition) {
            if (enterAnimation != null) add.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (exitAnimation != null) remove.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        TransitionManager.beginDelayedTransition(view, TransitionSet().apply {
            enterAnimation?.let { addTransition(it) }
            exitAnimation?.let { addTransition(it) }
            duration = if (candidateExpandTransition) 190L else 100L
            if (candidateExpandTransition) {
                interpolator = EXPAND_INTERPOLATOR
                addListener(object : Transition.TransitionListener {
                    override fun onTransitionStart(transition: Transition) = Unit
                    override fun onTransitionEnd(transition: Transition) {
                        transition.removeListener(this)
                        restoreLayers()
                    }
                    override fun onTransitionCancel(transition: Transition) {
                        transition.removeListener(this)
                        restoreLayers()
                    }
                    override fun onTransitionPause(transition: Transition) = Unit
                    override fun onTransitionResume(transition: Transition) = Unit
                })
            }
        })
    }

    /**
     * Associate essential window with its key and add it to scope
     * If [createView] is `true`, the view will be created immediately.
     * Otherwise, it will be created during preload or on first attach.
     */
    fun <R> addEssentialWindow(
        window: R,
        createView: Boolean = false
    ) where R : InputWindow, R : EssentialWindow {
        if (window.key in essentialWindows) {
            if (essentialWindows[window.key]!!.first === window) {
                Timber.d("Skip adding essential window $window")
                if (createView) preloadEssentialWindow(window.key)
                return
            } else
                throw IllegalStateException("${window.key} is already occupied")
        }
        scope += window
        val view = if (createView) window.onCreateView() else null
        essentialWindows[window.key] = window to view
    }

    /** Create and cache a registered window's view without attaching it or broadcasting. */
    fun preloadEssentialWindow(windowKey: EssentialWindow.Key): View {
        val (window, cachedView) = essentialWindows[windowKey]
            ?: throw IllegalArgumentException("Unable to find essential window associated with $windowKey")
        return cachedView ?: window.onCreateView().also {
            essentialWindows[windowKey] = window to it
        }
    }

    fun getEssentialWindow(windowKey: EssentialWindow.Key) =
        essentialWindows[windowKey]?.first
            ?: throw IllegalArgumentException("Unable to find essential window associated with $windowKey")

    /**
     * Attach an essential window by key
     * IMPORTANT: the window key must be known,
     * i.e. the essential window should be added first via [addEssentialWindow].
     * Moreover, [attachWindow] can also add the essential window with key.
     */
    fun attachWindow(windowKey: EssentialWindow.Key) {
        essentialWindows[windowKey]?.let { (window, _) ->
            attachWindow(window)
        } ?: throw IllegalStateException("$windowKey is not a known essential window key")
    }

    /**
     * Remove an essential window
     */
    fun removeEssentialWindow(windowKey: EssentialWindow.Key) {
        val (window, _) = essentialWindows[windowKey]
            ?: throw IllegalStateException("$windowKey is not a known essential window key")
        if (currentWindow === window)
            throw IllegalStateException("$windowKey cannot be removed when it's active")
        // remove from scope
        scope -= window
        // remove from map
        essentialWindows.remove(windowKey)
    }

    /**
     * Attach a new window, removing the old one
     * This function initialize the view for windows and save it for essential windows.
     * [attachWindow] includes the operation done by [addEssentialWindow].
     */
    fun attachWindow(window: InputWindow) {
        if (window === currentWindow) {
            // Reattaching the active view is not a harmless refresh: detaching it cancels
            // in-flight key gestures and transiently unhooks its listeners.
            Timber.d("Skip attaching $window")
            return
        }
        val newView = if (window is EssentialWindow) {
            // keep the view for essential windows
            if (window.key !in essentialWindows) essentialWindows[window.key] = window to null
            preloadEssentialWindow(window.key)
        } else {
            // add the new window to scope, except essential windows (they are always in scope)
            scope += window
            window.onCreateView()
        }
        // allow the incoming window to adjust surrounding layout before the old one is removed,
        // so switches that depend on external layout changes can land in the final position directly.
        if (window is EssentialWindow)
            window.beforeAttached()
        if (currentWindow != null) {
            val oldWindow = currentWindow!!
            val oldView = currentView!!
            val isCandidateExpandTransition =
                (oldWindow is org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow &&
                    window is org.fcitx.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow<*>) ||
                (oldWindow is org.fcitx.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow<*> &&
                    window is org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow)
            prepareAnimation(
                oldWindow.exitAnimation(window),
                window.enterAnimation(oldWindow),
                oldView,
                newView,
                candidateExpandTransition = isCandidateExpandTransition
            )
            // notify the window that it will be detached
            oldWindow.onDetached()
            // remove the old window from layout
            view.removeView(oldView)
            // broadcast the old window was removed from layout
            broadcaster.onWindowDetached(oldWindow)
            Timber.d("Detach $oldWindow")
            // finally remove the old window from scope only if it's not an essential window,
            if (oldWindow !is EssentialWindow)
                scope -= oldWindow
        }
        // add the new window to layout
        view.apply { add(newView, lParams(matchParent, matchParent)) }
        currentView = newView
        Timber.d("Attach $window")
        // notify the window it was attached
        currentWindow = window
        window.onAttached()
        if (currentWindow !== window) return
        onWindowChanged?.invoke(window)
        // broadcast the new window was added to layout
        broadcaster.onWindowAttached(window)
    }

    override val view: FrameLayout by lazy { context.frameLayout(R.id.input_window) }

    override fun onScopeSetupFinished(scope: DynamicScope) {
        this.scope = scope
    }

    fun isAttached(window: InputWindow) = currentWindow === window

    fun currentWindowOrNull(): InputWindow? = currentWindow

    private companion object {
        val EXPAND_INTERPOLATOR = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
