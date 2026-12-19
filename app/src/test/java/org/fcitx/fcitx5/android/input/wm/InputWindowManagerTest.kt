/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.wm

import android.view.ContextThemeWrapper
import android.view.View
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcaster
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class InputWindowManagerTest {
    @Test fun preloadingAndRegisteringAgainReuseTheDetachedViewWithoutPublishing() = withManager { manager ->
        val window = EssentialTestWindow()
        val published = mutableListOf<InputWindow>()
        manager.onWindowChanged = { published += it }
        manager.addEssentialWindow(window)
        val cachedView = manager.preloadEssentialWindow(window.key)
        manager.addEssentialWindow(window)
        assertSame(cachedView, manager.preloadEssentialWindow(window.key))
        assertEquals(1, window.creates)
        assertEquals(0, window.beforeAttaches)
        assertEquals(0, window.attaches)
        assertNull(cachedView.parent)
        assertNull(manager.currentWindowOrNull())
        assertEquals(emptyList<InputWindow>(), published)

        manager.attachWindow(window.key)
        assertSame(cachedView, manager.view.getChildAt(0))
        assertEquals(1, window.creates)
        assertEquals(1, window.beforeAttaches)
        assertEquals(1, window.attaches)
        assertEquals(listOf(window), published)
    }

    @Test fun eagerRegistrationAfterLazyRegistrationCreatesTheViewOnlyOnce() = withManager { manager ->
        val window = EssentialTestWindow()
        manager.addEssentialWindow(window)
        manager.addEssentialWindow(window, createView = true)
        manager.addEssentialWindow(window, createView = true)
        assertEquals(1, window.creates)
        assertEquals(0, window.attaches)
        manager.attachWindow(window)
        assertEquals(1, window.creates)
    }

    private fun withManager(test: (InputWindowManager) -> Unit) {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), 0)
        val broadcaster = InputBroadcaster()
        val manager = InputWindowManager()
        val scope = DynamicScope().apply {
            this += context.wrapToUniqueComponent()
            this += broadcaster
            this += manager
        }
        broadcaster.onScopeSetupFinished(scope)
        try { test(manager) } finally { scope.clear() }
    }

    @Test fun redirectDuringAttachKeepsTheFinalWindowAndPublishesItOnce() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), 0)
        val broadcaster = InputBroadcaster()
        val manager = InputWindowManager()
        val scope = DynamicScope().apply {
            this += context.wrapToUniqueComponent()
            this += broadcaster
            this += manager
        }
        broadcaster.onScopeSetupFinished(scope)
        val destination = EssentialTestWindow()
        val published = mutableListOf<InputWindow>()
        manager.onWindowChanged = { published += it }
        try {
            manager.addEssentialWindow(destination)
            manager.attachWindow(RedirectWindow { manager.attachWindow(destination) })
            assertSame(destination, manager.currentWindowOrNull())
            assertEquals(listOf(destination), published)
            assertEquals(1, manager.view.childCount)
            assertEquals(1, destination.attaches)
        } finally { scope.clear() }
    }

    private class RedirectWindow(private val redirect: () -> Unit) :
        InputWindow.SimpleInputWindow<RedirectWindow>(RedirectWindow::class) {
        override fun onCreateView(): View = View(RuntimeEnvironment.getApplication())
        override fun onAttached() = redirect()
        override fun onDetached() = Unit
    }

    @Test fun attachingTheCurrentWindowDoesNotDetachOrReattachIt() {
        val application = RuntimeEnvironment.getApplication()
        val context = ContextThemeWrapper(application, 0)
        val broadcaster = InputBroadcaster()
        val manager = InputWindowManager()
        val scope = DynamicScope().apply {
            this += context.wrapToUniqueComponent()
            this += broadcaster
            this += manager
        }
        broadcaster.onScopeSetupFinished(scope)
        val window = EssentialTestWindow()
        try {
            manager.addEssentialWindow(window, createView = true)
            manager.attachWindow(window)
            manager.attachWindow(window)

            assertEquals(1, window.creates)
            assertEquals(1, window.beforeAttaches)
            assertEquals(1, window.attaches)
            assertEquals(0, window.detaches)
            assertSame(window, manager.currentWindowOrNull())
        } finally {
            scope.clear()
        }
    }

    private class EssentialTestWindow :
        InputWindow.SimpleInputWindow<EssentialTestWindow>(EssentialTestWindow::class),
        EssentialWindow {
        object Key : EssentialWindow.Key

        override val key = Key
        var creates = 0
        var beforeAttaches = 0
        var attaches = 0
        var detaches = 0

        override fun onCreateView(): View {
            creates++
            return View(RuntimeEnvironment.getApplication())
        }

        override fun beforeAttached() { beforeAttaches++ }
        override fun onAttached() { attaches++ }
        override fun onDetached() { detaches++ }
    }
}
