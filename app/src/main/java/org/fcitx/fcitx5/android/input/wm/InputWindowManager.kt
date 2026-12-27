/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.wm

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.transition.Transition
import androidx.transition.TransitionManager
import androidx.transition.TransitionSet
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateLayout
import org.fcitx.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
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

    private var drawerAnimator: ValueAnimator? = null
    private var drawerPendingPreDraw: Pair<View, ViewTreeObserver.OnPreDrawListener>? = null
    private var drawerPendingTimeout: Runnable? = null
    private var drawerCleanup: (() -> Unit)? = null

    private fun cancelCandidateDrawerTransition() {
        drawerPendingPreDraw?.let { (target, listener) ->
            if (target.viewTreeObserver.isAlive) {
                target.viewTreeObserver.removeOnPreDrawListener(listener)
            }
        }
        drawerPendingPreDraw = null
        drawerPendingTimeout?.let { timeout ->
            view.removeCallbacks(timeout)
        }
        drawerPendingTimeout = null
        drawerAnimator?.let { anim ->
            drawerAnimator = null
            anim.cancel()
        }
        drawerCleanup?.let { cleanup ->
            drawerCleanup = null
            cleanup()
        }
    }

    private fun runCandidateDrawerTransition(
        layout: ExpandedCandidateLayout,
        removeView: View,
        expanding: Boolean
    ) {
        val drawer = layout.drawerPanel
        val upRow = layout.pageUpRow
        val dnRow = layout.pageDnRow
        val bsRow = layout.backspaceRow
        val retRow = layout.returnRow

        val oldDrawerLayer = drawer.layerType
        val oldUpLayer = upRow?.layerType ?: View.LAYER_TYPE_NONE
        val oldDnLayer = dnRow?.layerType ?: View.LAYER_TYPE_NONE
        val oldUpBg = upRow?.background
        val oldDnBg = dnRow?.background
        val oldUpZ = upRow?.translationZ ?: 0f
        val oldDnZ = dnRow?.translationZ ?: 0f
        val oldBsZ = bsRow?.translationZ ?: 0f
        val oldRetZ = retRow?.translationZ ?: 0f

        var cleaned = false
        val cleanup = {
            if (!cleaned) {
                cleaned = true
                drawer.translationX = 0f
                drawer.setLayerType(oldDrawerLayer, null)
                upRow?.apply {
                    translationY = 0f
                    alpha = 1f
                    translationZ = oldUpZ
                    background = oldUpBg
                    setLayerType(oldUpLayer, null)
                }
                dnRow?.apply {
                    translationY = 0f
                    alpha = 1f
                    translationZ = oldDnZ
                    background = oldDnBg
                    setLayerType(oldDnLayer, null)
                }
                bsRow?.translationZ = oldBsZ
                retRow?.translationZ = oldRetZ
                view.removeView(removeView)
            }
        }
        drawerCleanup = cleanup

        fun resolveGeometry(): Triple<Float, Float, Float> {
            val isRtl = layout.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val drawerWidth = (drawer.width.takeIf { it > 0 }
                ?: (view.width * 0.85f).toInt().takeIf { it > 0 }
                ?: 1).toFloat()
            val edgeX = if (isRtl) drawerWidth else -drawerWidth

            val fallbackRowH = (layout.height.takeIf { it > 0 } ?: view.height) / 4f
            val anchorTop = bsRow?.top?.takeIf { it > 0 }?.toFloat()
            val upOffset = if (upRow != null && anchorTop != null) {
                (anchorTop - upRow.top).coerceAtLeast(0f)
            } else {
                fallbackRowH * 2f
            }
            val dnOffset = if (dnRow != null && anchorTop != null) {
                (anchorTop - dnRow.top).coerceAtLeast(0f)
            } else {
                fallbackRowH
            }
            return Triple(edgeX, upOffset, dnOffset)
        }

        fun applyFrame(progress: Float, edgeX: Float, upOffset: Float, dnOffset: Float) {
            if (expanding) {
                val inv = 1f - progress
                drawer.translationX = edgeX * inv
                upRow?.translationY = upOffset * inv
                dnRow?.translationY = dnOffset * inv
                val btnAlpha = (progress * 2.2f).coerceIn(0f, 1f)
                upRow?.alpha = btnAlpha
                dnRow?.alpha = btnAlpha
            } else {
                drawer.translationX = edgeX * progress
                upRow?.translationY = upOffset * progress
                dnRow?.translationY = dnOffset * progress
                val btnAlpha = (1f - progress * 2.0f).coerceIn(0f, 1f)
                upRow?.alpha = btnAlpha
                dnRow?.alpha = btnAlpha
            }
        }

        var started = false
        fun startAnimator() {
            if (started || cleaned) return
            started = true
            drawerPendingPreDraw?.let { (target, listener) ->
                if (target.viewTreeObserver.isAlive) {
                    target.viewTreeObserver.removeOnPreDrawListener(listener)
                }
            }
            drawerPendingPreDraw = null
            drawerPendingTimeout?.let { view.removeCallbacks(it) }
            drawerPendingTimeout = null

            val (edgeX, upOffset, dnOffset) = resolveGeometry()
            val hasCandidates = layout.recyclerView.childCount > 0

            // Only promote drawer to a hardware layer when candidates are already laid out;
            // caching an empty RecyclerView hides newly bound items until the layer is cleared.
            if (hasCandidates) {
                drawer.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
            upRow?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            dnRow?.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            // Give popping page buttons an opaque backdrop matching the drawer so they
            // cleanly cover right-edge keys as they rise without fading the keyboard.
            val bgColor = layout.drawerBackgroundColor
            if (oldUpBg == null) upRow?.setBackgroundColor(bgColor)
            if (oldDnBg == null) dnRow?.setBackgroundColor(bgColor)

            // Ensure page buttons emerge from behind Backspace/Enter.
            upRow?.translationZ = 0f
            dnRow?.translationZ = 1f
            bsRow?.translationZ = 2f
            retRow?.translationZ = 2f

            applyFrame(0f, edgeX, upOffset, dnOffset)

            val anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (expanding) 240L else 210L
                interpolator = if (expanding) EXPAND_INTERPOLATOR else COLLAPSE_INTERPOLATOR
                addUpdateListener {
                    applyFrame(it.animatedValue as Float, edgeX, upOffset, dnOffset)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (drawerAnimator === animation) drawerAnimator = null
                        if (drawerCleanup === cleanup) drawerCleanup = null
                        cleanup()
                    }
                })
            }
            drawerAnimator = anim
            anim.start()
        }

        if (expanding) {
            // Keep the drawer offscreen and page buttons hidden while Paging3 binds the
            // first screen of candidates so the drawer slides in already populated instead
            // of sliding a blank panel and stalling mid-animation.
            val (edgeX, upOffset, dnOffset) = resolveGeometry()
            applyFrame(0f, edgeX, upOffset, dnOffset)
            val isReady = { layout.isLaidOut && layout.recyclerView.childCount > 0 }
            if (isReady()) {
                startAnimator()
            } else {
                val preDraw = object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        if (isReady()) {
                            startAnimator()
                            return true
                        }
                        // Keep initial offscreen state while waiting for first candidate page.
                        val (cx, cu, cd) = resolveGeometry()
                        applyFrame(0f, cx, cu, cd)
                        return true
                    }
                }
                drawerPendingPreDraw = layout to preDraw
                layout.viewTreeObserver.addOnPreDrawListener(preDraw)
                // Safety fallback if the expanded list stays empty (e.g. stroke filter only).
                val timeout = Runnable { startAnimator() }
                drawerPendingTimeout = timeout
                view.postDelayed(timeout, DRAWER_READY_TIMEOUT_MS)
            }
        } else {
            startAnimator()
        }
    }

    private fun prepareAnimation(
        exitAnimation: Transition?,
        enterAnimation: Transition?,
        remove: View,
        add: View
    ) {
        if (disableAnimation || (exitAnimation == null && enterAnimation == null)) {
            TransitionManager.endTransitions(view)
            return
        }
        enterAnimation?.addTarget(add)
        exitAnimation?.addTarget(remove)
        TransitionManager.beginDelayedTransition(view, TransitionSet().apply {
            enterAnimation?.let { addTransition(it) }
            exitAnimation?.let { addTransition(it) }
            duration = 100L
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
        cancelCandidateDrawerTransition()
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
        val oldWindow = currentWindow
        val oldView = currentView
        val expandingDrawer = oldWindow is KeyboardWindow &&
            window is BaseExpandedCandidateWindow<*> &&
            newView is ExpandedCandidateLayout
        val collapsingDrawer = oldWindow is BaseExpandedCandidateWindow<*> &&
            window is KeyboardWindow &&
            oldView is ExpandedCandidateLayout
        val useDrawerTransition = !disableAnimation && (expandingDrawer || collapsingDrawer)

        if (useDrawerTransition && oldWindow != null) {
            val requiredOldView = oldView!!
            TransitionManager.endTransitions(view)
            oldWindow.onDetached()
            broadcaster.onWindowDetached(oldWindow)
            Timber.d("Detach $oldWindow (drawer transition)")
            if (oldWindow !is EssentialWindow)
                scope -= oldWindow
            if (expandingDrawer) {
                // Keep KeyboardWindow visible at index 0 with zero fade underneath.
                view.apply { add(newView, lParams(matchParent, matchParent)) }
            } else {
                // Place KeyboardWindow underneath the departing drawer at alpha 1.
                view.apply { addView(newView, 0, lParams(matchParent, matchParent)) }
            }
            currentView = newView
            Timber.d("Attach $window (drawer transition)")
            currentWindow = window
            window.onAttached()
            if (currentWindow !== window) return
            onWindowChanged?.invoke(window)
            broadcaster.onWindowAttached(window)
            val drawerLayout = if (expandingDrawer) newView as ExpandedCandidateLayout else requiredOldView as ExpandedCandidateLayout
            runCandidateDrawerTransition(
                layout = drawerLayout,
                removeView = requiredOldView,
                expanding = expandingDrawer
            )
            return
        }

        if (oldWindow != null && oldView != null) {
            prepareAnimation(
                oldWindow.exitAnimation(window),
                window.enterAnimation(oldWindow),
                oldView,
                newView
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
        val COLLAPSE_INTERPOLATOR = android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f)
        const val DRAWER_READY_TIMEOUT_MS = 160L
    }
}
