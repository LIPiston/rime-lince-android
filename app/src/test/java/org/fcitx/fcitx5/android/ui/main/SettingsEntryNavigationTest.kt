/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.UserManager
import android.widget.TextView
import android.widget.FrameLayout
import android.view.View
import androidx.core.view.allViews
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.lifecycle.ViewModelProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.fragment.findNavController
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.DirectRimeConfig
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.core.DirectRimeStatusMenu
import org.fcitx.fcitx5.android.core.DirectRimeInputMethodEntryCache
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RimeSwitchSettings
import org.fcitx.fcitx5.android.core.RimeSwitchTarget
import org.fcitx.fcitx5.android.core.RimeSwitchUpdate
import org.fcitx.fcitx5.android.core.RimeSwitches
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestDelegate
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestShadow
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.RimeAssistantFiles
import org.fcitx.fcitx5.android.input.keyboard.StrokeGestureSensitivityLevel
import org.fcitx.fcitx5.android.ui.main.modified.MyListPreferenceDialogFragment
import org.fcitx.fcitx5.android.ui.main.modified.restore
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardGroupFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.AdvancedSettingsFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.DataBackupFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.RimeSchemeUpdatesFragment
import org.fcitx.fcitx5.android.ui.main.settings.group.SettingsGroupFragment
import org.fcitx.fcitx5.android.ui.main.settings.group.SettingsGroupSpecs
import org.fcitx.fcitx5.android.ui.main.settings.im.InputMethodConfigFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.webdav.WebDavSyncActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.UserDictionaryImportActivity
import org.fcitx.fcitx5.android.ui.main.settings.im.RimeEngineManagerActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.ui.main.settings.search.SettingsSearchIndex
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.Const
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 35], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, FcitxDaemonTestShadow::class])
class SettingsEntryNavigationTest {
    @get:Rule val temp = TemporaryFolder()
    private var originalAppPrefs: AppPrefs? = null
    private lateinit var navigationStorage: SharedPreferences

    @Before fun prepareDaemon() {
        val application = RuntimeEnvironment.getApplication()
        originalAppPrefs = AppPrefs.getInstance()
        // The editor shadow binds AppPrefs to editor-test, but real preference widgets use the
        // default file. Rebind only this test to the same storage used by PreferenceManager.
        val storageContext = if (Build.VERSION.SDK_INT >= 24 &&
            !application.getSystemService(UserManager::class.java).isUserUnlocked) {
            application.createDeviceProtectedStorageContext()
        } else application
        navigationStorage = PreferenceManager.getDefaultSharedPreferences(storageContext)
        ReflectionHelpers.setStaticField(AppPrefs::class.java, "instance", null)
        AppPrefs.init(navigationStorage)
        org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager.init(application)
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate())
    }

    @After fun resetDaemon() {
        try {
            if (::navigationStorage.isInitialized) {
                val current = AppPrefs.getInstance()
                val listener = ReflectionHelpers.getField<SharedPreferences.OnSharedPreferenceChangeListener>(
                    current, "onSharedPreferenceChangeListener")
                navigationStorage.unregisterOnSharedPreferenceChangeListener(listener)
            }
        } finally {
            originalAppPrefs?.let { ReflectionHelpers.setStaticField(AppPrefs::class.java, "instance", it) }
            FcitxDaemonTestShadow.reset()
        }
    }

    private fun page(resumed: Boolean = false, block: (MainActivity, () -> PreferenceFragmentCompat) -> Unit) {
        // STARTED is enough to navigate; About's foreground release check is outside this test.
        val controller = Robolectric.buildActivity(MainActivity::class.java, Intent()).create().start().visible()
        if (resumed) controller.resume()
        var failure: Throwable? = null
        try {
            val activity = controller.get()
            val nav = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            fun current(): PreferenceFragmentCompat {
                nav.childFragmentManager.executePendingTransactions()
                return nav.childFragmentManager.primaryNavigationFragment as PreferenceFragmentCompat
            }
            block(activity, ::current)
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try {
                if (resumed) controller.pause()
                controller.stop().destroy()
            } catch (cleanup: Throwable) {
                if (failure != null) failure.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    private fun PreferenceGroup.entries(): List<Preference> = (0 until preferenceCount).map(::getPreference)
    private fun PreferenceGroup.find(title: CharSequence): Preference = entries().firstOrNull { it.title == title }
        ?: entries().filterIsInstance<PreferenceGroup>().firstNotNullOfOrNull { group ->
            runCatching { group.find(title) }.getOrNull()
        } ?: error("Missing preference: $title")

    @Test fun splitOptionsStayOffOnFirstVisitAndResetWithoutOverwritingSavedChoices() = page { activity, current ->
        val keyboard = AppPrefs.getInstance().keyboard
        val options = listOf(keyboard.splitKeyboardUseLandscapeLayout,
            keyboard.splitKeyboardDuplicateMiddleKey, keyboard.splitKeyboardAlignHalves)
        assertTrue(navigationStorage.edit().apply { options.forEach { remove(it.key) } }.commit())
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        fun openOptions(): List<SwitchPreferenceCompat> {
            host.navController.navigate(SettingsRoute.KeyboardModes)
            val fragment = current()
            return options.map { checkNotNull(fragment.findPreference<SwitchPreferenceCompat>(it.key)) }
        }
        fun assertOptions(expected: Boolean, switches: List<SwitchPreferenceCompat>) {
            options.zip(switches).forEach { (option, switch) ->
                assertFalse(option.key, option.defaultValue)
                assertSame(navigationStorage, switch.sharedPreferences)
                assertEquals(option.key, expected, switch.isChecked)
                assertEquals(option.key, expected, option.getValue())
                assertEquals(option.key, expected, navigationStorage.getBoolean(option.key, !expected))
            }
        }

        val switches = openOptions()
        assertOptions(false, switches)
        switches.forEach { it.isChecked = true }
        assertOptions(true, switches)
        assertTrue(host.navController.popBackStack())
        current()
        val savedSwitches = openOptions()
        assertOptions(true, savedSwitches)
        savedSwitches.forEach { it.restore() }
        assertOptions(false, savedSwitches)
        assertTrue(host.navController.popBackStack())
        current()
        assertOptions(false, openOptions())
    }

    @Test fun movedControlsHaveOneSearchDestinationAndKeepTheirScrollTargets() = page { activity, _ ->
        val entries = SettingsSearchIndex.entries(activity)
        val preedit = entries.single { it.titleRes == R.string.direct_rime_preedit_mode }
        assertEquals(SettingsRoute.PreeditMode, preedit.route)
        assertEquals("PreeditMode", preedit.preferenceKey)
        assertEquals(listOf(R.string.settings_search_group_android, R.string.settings_group_input,
            R.string.lince_input_style), preedit.pathRes)
        val shape = entries.single { it.titleRes == R.string.key_radius }
        assertEquals(SettingsRoute.KeyboardStyle, shape.route)
        assertEquals("key_radius", shape.preferenceKey)
        assertTrue(shape.pathRes.contains(R.string.keyboard_style))
        val appearance = entries.single { it.titleRes == R.string.follow_system_day_night_theme }
        assertEquals(SettingsRoute.Theme, appearance.route)
        assertNull(appearance.preferenceKey)
    }

    @Test fun personalContextOrderingIsDefaultOnAndHasNoVisibleToggle() = page { activity, current ->
        // Old installs may retain this hidden key. Runtime ordering ignores it and stays enabled.
        assertTrue(navigationStorage.edit()
            .putString("personal_context_preference_enabled", "legacy-hidden")
            .putString("context_pair_rerank_enabled", "legacy-hidden").commit())
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI))
        val ai = current()
        assertNotNull(ai.findPreference<Preference>("personal_context_preference_info"))
        assertNotNull(ai.findPreference<Preference>("personal_context_preference_clear"))
        assertNull(ai.findPreference<Preference>("personal_context_preference_enabled"))
        assertNull(ai.findPreference<Preference>("context_pair_rerank_enabled"))
        val index = SettingsSearchIndex.entries(activity)
        assertTrue(index.none { it.preferenceKey == "personal_context_preference_enabled" ||
            it.preferenceKey == "context_pair_rerank_enabled" })
        val clear = index.single { it.titleRes == R.string.personal_context_preference_clear }
        assertEquals(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI), clear.route)
        assertEquals("personal_context_preference_clear", clear.preferenceKey)
    }

    @Test fun appearanceGroupKeepsThemeCustomizationWithoutIconThemeBundles() = page { activity, _ ->
        val entries = requireNotNull(SettingsGroupSpecs.find(SettingsGroupSpecs.ID_APPEARANCE))
            .entries(activity)
        assertTrue(entries.any { it.title == R.string.theme &&
            (it.action as? org.fcitx.fcitx5.android.ui.main.settings.group.SettingsGroupAction.Route)?.route == SettingsRoute.Theme })
        assertFalse(entries.any { it.title == R.string.icon_theme })
    }

    @Test fun inputPageKeepsOnlyStyleCorrectionAndMergedFuzzyEntry() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_input)).performClick()
        val fragment = current()
        val preferences = fragment.preferenceScreen.entries()
        assertEquals(listOf(R.string.lince_input_style, R.string.lince_input_correction)
            .map(activity::getString), preferences.filterIsInstance<PreferenceCategory>().map { it.title })
        assertEquals(listOf(R.string.keyboard_category_candidate, R.string.direct_rime_preedit_mode,
            R.string.candidates_window, R.string.pinyin_auto_correction, R.string.lince_fuzzy_settings)
            .map(activity::getString), preferences.filter { it.isVisible && it !is PreferenceCategory }.map { it.title })
        assertFalse(requireNotNull(fragment.findPreference<Preference>("scored_lattice_enabled")).isVisible)
        assertNull(fragment.findPreference<Preference>("rime_switches"))
        assertNull(fragment.findPreference<Preference>("personal_context_preference_enabled"))
        assertEquals(activity.getString(R.string.candidates_window_summary),
            fragment.preferenceScreen.find(activity.getString(R.string.candidates_window)).summary)

        fragment.preferenceScreen.find(activity.getString(R.string.lince_fuzzy_settings)).performClick()
        val fuzzy = current()
        assertEquals(activity.getString(R.string.lince_fuzzy_settings), fuzzy.settingsPageToolbar().title)
        val titles = listOf(R.string.lince_fuzzy_initials, R.string.lince_fuzzy_finals,
            R.string.lince_fuzzy_syllables, R.string.lince_fuzzy_legacy)
        assertEquals(titles.map(activity::getString), fuzzy.preferenceScreen.entries()
            .filterNot { it is PreferenceCategory }.map { it.title })
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        val index = SettingsSearchIndex.entries(activity)
        val sections = listOf("initials", "finals", "syllables", "legacy")
        titles.zip(sections).forEach { (title, section) ->
            val entry = index.single { it.titleRes == title }
            assertEquals(SettingsRoute.LinceInputSettings(section), entry.route)
            assertEquals(listOf(R.string.settings_search_group_android, R.string.settings_group_input,
                R.string.lince_fuzzy_settings), entry.pathRes)
            current().preferenceScreen.find(activity.getString(title)).performClick()
            assertTrue(current() is org.fcitx.fcitx5.android.ui.main.settings.behavior.LinceInputSettingsFragment)
            assertEquals(section, current().requireArguments().getString("section"))
            assertTrue(host.navController.popBackStack())
            current()
        }
    }

    @Test fun experimentalCorrectionRequiresEngineCapabilityAndKeepsItsOptInAcrossSwitches() {
        val events = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 8)
        var supported = true
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader,
            arrayOf(FcitxAPI::class.java)) { _, method, _ ->
            when (method.name) {
                "getEventFlow" -> events
                "supportsScoredCorrection" -> supported
                "rimeSwitchSettings" -> null
                "getInputSession" -> 0L
                else -> error("Unexpected engine read: ${method.name}")
            }
        } as FcitxAPI
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        val prefs = AppPrefs.getInstance()
        prefs.internal.scoredLatticeEnabled.setValue(false)
        prefs.keyboard.autoCorrection.setValue(true)
        page { activity, current ->
            current().preferenceScreen.find(activity.getString(R.string.settings_group_input)).performClick()
            val input = current()
            shadowOf(Looper.getMainLooper()).idle()
            val toggle = requireNotNull(input.findPreference<SwitchPreferenceCompat>("scored_lattice_enabled"))
            assertTrue(toggle.isVisible)
            assertFalse(toggle.isChecked)
            toggle.performClick()
            assertTrue(prefs.internal.scoredLatticeEnabled.getValue())

            val auto = requireNotNull(input.findPreference<SwitchPreferenceCompat>("pinyin_auto_correction"))
            auto.performClick()
            assertFalse(toggle.isEnabled)
            auto.performClick()
            assertTrue(toggle.isEnabled)

            supported = false
            assertTrue(events.tryEmit(FcitxEvent.RimeSettingsEvent(false)))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(toggle.isVisible)
            assertTrue(events.tryEmit(FcitxEvent.RimeSettingsEvent(true)))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(toggle.isVisible)
            assertTrue(prefs.internal.scoredLatticeEnabled.getValue())

            supported = true
            assertTrue(events.tryEmit(FcitxEvent.RimeSettingsEvent(true)))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(toggle.isVisible)
            assertTrue(toggle.isChecked)
            toggle.performClick()
            assertFalse(prefs.internal.scoredLatticeEnabled.getValue())
        }
    }

    @Test fun experimentalCorrectionCapabilityQueryIgnoresUnrelatedEventsButCancelsOnInvalidation() {
        val events = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 8)
        var supported = true
        var queryGate = CompletableDeferred<Boolean>()
        var queryStarted = CompletableDeferred<Unit>()
        var queryCancelled = CompletableDeferred<Unit>()
        val delegatedApi = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader,
            arrayOf(FcitxAPI::class.java)) { _, method, _ ->
            when (method.name) {
                "getEventFlow" -> events
                "getInputSession" -> 0L
                "rimeSwitchSettings" -> null
                else -> error("Unexpected engine read: ${method.name}")
            }
        } as FcitxAPI
        val api = object : FcitxAPI by delegatedApi {
            override suspend fun supportsScoredCorrection(): Boolean {
                queryStarted.complete(Unit)
                return try {
                    queryGate.await()
                } catch (cancelled: CancellationException) {
                    queryCancelled.complete(Unit)
                    throw cancelled
                }
            }
        }
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        val prefs = AppPrefs.getInstance()
        prefs.internal.scoredLatticeEnabled.setValue(false)
        prefs.keyboard.autoCorrection.setValue(true)
        page { activity, current ->
            current().preferenceScreen.find(activity.getString(R.string.settings_group_input)).performClick()
            val input = current()
            val toggle = requireNotNull(input.findPreference<SwitchPreferenceCompat>("scored_lattice_enabled"))
            fun awaitUi(condition: () -> Boolean, message: String) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                do {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (condition()) return
                    Thread.sleep(10)
                } while (System.nanoTime() < deadline)
                assertTrue(message, condition())
            }

            awaitUi({ queryStarted.isCompleted }, "Initial capability query did not start")
            assertFalse(toggle.isVisible)
            assertTrue(events.tryEmit(FcitxEvent.CandidateListEvent(FcitxEvent.CandidateListEvent.Data())))
            assertTrue(events.tryEmit(FcitxEvent.CommitStringEvent(
                FcitxEvent.CommitStringEvent.Data("unrelated", 0))))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Unrelated events must not cancel the capability query", queryCancelled.isCompleted)
            queryGate.complete(supported)
            awaitUi({ toggle.isVisible }, "Capability query result was lost after unrelated events")

            queryGate = CompletableDeferred()
            queryStarted = CompletableDeferred()
            queryCancelled = CompletableDeferred()
            assertTrue(events.tryEmit(FcitxEvent.RimeSettingsEvent(true)))
            awaitUi({ queryStarted.isCompleted }, "Related capability query did not start")
            assertFalse(toggle.isVisible)
            assertTrue(events.tryEmit(FcitxEvent.CandidateListEvent(FcitxEvent.CandidateListEvent.Data())))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Unrelated event must not cancel the replacement query", queryCancelled.isCompleted)
            assertTrue(events.tryEmit(FcitxEvent.RimeSettingsEvent(false)))
            awaitUi({ queryCancelled.isCompleted }, "Invalidation did not cancel the capability query")
            assertFalse(toggle.isVisible)
        }
    }

    @Test fun aiAndVoiceHaveIndependentHomeEntriesAndSearchScrollTargets() = page { activity, current ->
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        current().preferenceScreen.find(activity.getString(R.string.settings_group_ai)).performClick()
        val ai = current()
        assertEquals(activity.getString(R.string.settings_group_ai), ai.settingsPageToolbar().title)
        assertNotNull(ai.findPreference<Preference>("personal_context_preference_info"))
        assertNull(ai.findPreference<Preference>("personal_context_preference_enabled"))
        assertNull(ai.findPreference<Preference>("context_pair_rerank_enabled"))
        assertNotNull(ai.findPreference<Preference>("personal_context_preference_clear"))
        assertNull(ai.findPreference<Preference>("pinyin_auto_correction"))
        val index = SettingsSearchIndex.entries(activity)
        val entry = index.single { it.titleRes == R.string.personal_context_preference_clear }
        assertEquals(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI), entry.route)
        assertEquals(listOf(R.string.settings_search_group_android, R.string.settings_group_ai), entry.pathRes)
        assertEquals("personal_context_preference_clear", entry.preferenceKey)
        assertNotNull(ai.findPreference<Preference>(checkNotNull(entry.preferenceKey)))
        for (query in listOf("Qwen", "千问")) {
            assertTrue(index.filter { it.matches(activity, query) }.any {
                it.route == SettingsRoute.LinceInputSettings("grammar") })
        }
        assertTrue(host.navController.popBackStack())
        current().preferenceScreen.find(activity.getString(R.string.keyboard_category_voice)).performClick()
        val voice = current()
        assertTrue(voice is KeyboardGroupFragment)
        val preferred = checkNotNull(voice.findPreference<ListPreference>("preferred_voice_input"))
        assertEquals(listOf(preferred), voice.preferenceScreen.entries().filterNot { it is PreferenceCategory })
        val voiceEntry = index.single { it.titleRes == R.string.preferred_voice_input }
        assertEquals(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_VOICE), voiceEntry.route)
        assertEquals("preferred_voice_input", voiceEntry.preferenceKey)
        assertEquals(listOf(R.string.settings_search_group_android, R.string.keyboard_category_voice), voiceEntry.pathRes)
    }

    @Test fun predictionLearningIsOptInAndPreservesSavedChoice() {
        val option = AppPrefs.getInstance().internal.predictionLearningEnabled
        // Unknown legacy keys, even of an unexpected type, must be ignored during upgrade.
        assertTrue(navigationStorage.edit().remove(option.key)
            .putString("neural_rerank_enabled", "obsolete")
            .putString("neural_rerank_model", "old-model").commit())
        assertFalse(option.getValue())
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI))
            val page = current()
            val switch = checkNotNull(page.findPreference<SwitchPreferenceCompat>(option.key))
            assertFalse(switch.isChecked)
            assertNotNull(page.findPreference<Preference>("prediction_learning_clear"))
            switch.performClick()
            assertTrue(switch.isChecked)
            assertTrue(option.getValue())
            val entry = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.prediction_learning_enabled }
            assertEquals(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI), entry.route)
            assertEquals(option.key, entry.preferenceKey)
        }
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI))
            val switch = checkNotNull(current().findPreference<SwitchPreferenceCompat>(option.key))
            assertTrue(switch.isChecked)
            switch.performClick()
            assertFalse(option.getValue())
        }
    }

    @Test fun spatialTouchDefaultsOnPreservesSavedChoiceAndRequiresClearConfirmation() {
        val option = AppPrefs.getInstance().internal.spatialTouchEnabled
        assertTrue(navigationStorage.edit().remove(option.key).commit())
        assertTrue(option.defaultValue)
        assertTrue(option.getValue())
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI))
            val screen = current()
            val switch = checkNotNull(screen.findPreference<SwitchPreferenceCompat>(option.key))
            assertTrue(switch.isChecked)
            switch.performClick()
            assertFalse(option.getValue())
            val clear = checkNotNull(screen.findPreference<Preference>("spatial_touch_clear"))
            assertFalse(clear.isPersistent)
            clear.performClick()
            val dialog = checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog() as? AlertDialog)
            assertTrue(dialog.isShowing)
            assertEquals(activity.getString(R.string.spatial_touch_clear_confirm),
                dialog.findViewById<TextView>(android.R.id.message)?.text.toString())
            dialog.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.isShowing)
            val entries = SettingsSearchIndex.entries(activity)
            for ((title, key) in listOf(R.string.spatial_touch_enabled to option.key,
                R.string.spatial_touch_clear to "spatial_touch_clear")) {
                val entry = entries.single { it.titleRes == title }
                assertEquals(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI), entry.route)
                assertEquals(key, entry.preferenceKey)
            }
        }
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI))
            assertFalse(checkNotNull(current().findPreference<SwitchPreferenceCompat>(option.key)).isChecked)
            assertFalse(option.getValue())
        }
    }

    @Test fun toolsExposeSyncClipboardDirectlyAndTextEditingOnlyShowsTheBuiltinPanel() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_convenience)).performClick()
        val entries = current().preferenceScreen.entries()
        assertEquals(activity.getString(R.string.tools_section_panels), entries.first().title)
        assertEquals(listOf(R.string.clipboard, R.string.clipboard_sync_settings, R.string.text_editing, R.string.emoji_and_symbols)
            .map(activity::getString), entries.drop(1).map { it.title })
        current().preferenceScreen.find(activity.getString(R.string.clipboard_sync_settings)).performClick()
        assertEquals(org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardSyncSettingsActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className)
        val syncEntry = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.clipboard_sync_settings }
        assertEquals(org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardSyncSettingsActivity::class.java, syncEntry.activityClass)
        assertNull(syncEntry.route)
        assertEquals(listOf(R.string.settings_search_group_android, R.string.settings_group_convenience), syncEntry.pathRes)
        current().preferenceScreen.find(activity.getString(R.string.clipboard)).performClick()
        assertNull(current().findPreference<Preference>("clipboard_sync_settings_entry"))
        val navHost = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        assertTrue(navHost.navController.popBackStack())
        current().preferenceScreen.find(activity.getString(R.string.text_editing)).performClick()
        assertNull(current().findPreference<Preference>("text_editing_layout_editor"))
        assertNull(current().findPreference<Preference>("text_editing_layout_override"))
        assertFalse(checkNotNull(current().findPreference<Preference>("text_editing_builtin")).isSelectable)
        assertEquals(org.fcitx.fcitx5.android.ui.main.stats.InputStatsActivity::class.java,
            SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.stats_title }.activityClass)
    }

    @Test fun schemaSwitchGroupReflectsEngineChangesAndHasNoToolbarVisibilityOptions() {
        var enabled = true
        var reads = 0
        val flow = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 8)
        val calls = mutableListOf<RimeSwitchTarget>()
        fun actions() = DirectRimeStatusMenu.build(DirectRimeStatusMenu.State("lince", "猞猁拼音", false),
            listOf("lince" to "猞猁拼音"), listOf(
                listOf("prediction", if (enabled) "联想开 → 联想关" else "联想关 → 联想开", if (enabled) "1" else "0", ""),
                listOf("full_shape", "半角 → 全角", "0", ""),
                listOf("ascii_mode", "中 → 英", "0", ""),
                listOf("ascii_punct", "中文标点 → 英文标点", "0", ""),
                listOf("traditionalization", "简 → 繁", "0", ""),
                listOf("emoji", "表情开 → 表情关", "1", "")),
            DirectRimeStatusMenu.Labels("英文", "中文", "猞猁拼音"))
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            when (method.name) {
                "getEventFlow" -> flow
                "getInputSession" -> 8L
                "rimeSwitchSettings" -> { reads++; RimeSwitchSettings(8, actions()) }
                "updateRimeSwitch" -> {
                    calls += args!![0] as RimeSwitchTarget
                    enabled = args[1] as Boolean
                    RimeSwitchUpdate(true, RimeSwitchSettings(8, actions()))
                }
                else -> error("Unexpected engine operation: ${method.name}")
            }
        } as FcitxAPI
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            shadowOf(Looper.getMainLooper()).idle()
            var keysBeforeView: List<String?>? = null
            host.childFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentCreated(fm: FragmentManager, fragment: Fragment, savedInstanceState: Bundle?) {
                    if (fragment is SettingsGroupFragment) {
                        keysBeforeView = fragment.findPreference<PreferenceCategory>("rime_switches")?.entries()?.map { it.key }
                    }
                }
            }, false)
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_SCHEME))
            val fragment = current()
            assertTrue("Prepared switches must exist before the list view is created",
                keysBeforeView?.contains("rime_switch_option:prediction") == true)
            fun awaitUi(condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                do {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (condition()) return
                    Thread.sleep(10)
                } while (System.nanoTime() < deadline)
                assertTrue("Timed out waiting for switch state: " +
                    fragment.findPreference<Preference>("rime_switch_scope")?.summary, condition())
            }
            awaitUi { fragment.findPreference<SwitchPreferenceCompat>("rime_switch_option:prediction") != null }
            fun prediction() = fragment.findPreference<SwitchPreferenceCompat>("rime_switch_option:prediction")!!
            val original = prediction()
            assertEquals(1, reads)
            val category = fragment.findPreference<PreferenceCategory>("rime_switches")!!
            assertTrue(category.entries().contains(prediction()))
            assertNull(fragment.findPreference<Preference>("rime_switch_option:ascii_mode"))
            val switches = category.entries().filterIsInstance<SwitchPreferenceCompat>()
            assertEquals(setOf("rime_switch_option:prediction", "rime_switch_option:full_shape",
                "rime_switch_option:ascii_punct", "rime_switch_option:traditionalization",
                "rime_switch_option:emoji"), switches.map { it.key }.toSet())
            assertTrue(prediction().isChecked)
            assertTrue(prediction().callChangeListener(false))
            prediction().isChecked = false
            awaitUi { !prediction().isChecked }
            assertFalse(prediction().isChecked)
            assertEquals(listOf(RimeSwitchTarget(8, "lince", "prediction")), calls)

            enabled = true // A native state change is reflected on the settings page.
            assertTrue(flow.tryEmit(FcitxEvent.StatusAreaEvent(FcitxEvent.StatusAreaEvent.Data(
                actions(), DirectRimeInputMethodEntryCache().get(false, "lince", "猞猁拼音", "猞猁拼音"))).apply { inputSession = 8 }))
            awaitUi { prediction().isChecked }
            assertTrue(prediction().isChecked)
            assertSame(original, prediction())
            assertEquals(1, reads)
            assertTrue(flow.tryEmit(FcitxEvent.RimeSettingsEvent(false)))
            awaitUi { !prediction().isEnabled }
            assertTrue(prediction().isChecked)
            assertTrue(switches.all { !it.isEnabled })
            assertTrue(flow.tryEmit(FcitxEvent.RimeSettingsEvent(true)))
            awaitUi { prediction().isEnabled }
            assertEquals(2, reads)
            assertNull(fragment.findPreference<Preference>("rime_switch_visible_option:prediction"))
            assertTrue(RimeSwitches.toolbarActions(actions(), 8).isEmpty())
            assertEquals(1, calls.size)
            assertTrue(SettingsSearchIndex.entries(activity).any {
                it.titleRes == R.string.rime_switch_prediction && it.preferenceKey == "rime_switches" &&
                    it.route == SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_SCHEME)
            })
            assertFalse(SettingsSearchIndex.entries(activity).any { it.titleRes == R.string.rime_switch_ascii_mode })
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_INPUT))
            current()
            assertTrue(host.navController.popBackStack())
            val revisited = current()
            val restored = revisited.findPreference<PreferenceCategory>("rime_switches")!!
            assertEquals(restored.preferenceCount, restored.entries().map { it.key }.distinct().size)
            assertSame(original, revisited.findPreference<Preference>(original.key))
            assertEquals(2, reads)
        }
    }

    @Test fun schemeCardsShowOnlyEnabledChoicesAndUseTheDisplayedSession() {
        var selected = "lince"
        val choices = listOf(
            "lince" to "猞猁拼音", "lince_14" to "猞猁拼音·14键", "lince_9" to "猞猁拼音·九键",
            "double_pinyin" to "自然码双拼", "double_pinyin_14" to "自然码双拼·14键",
            "double_pinyin_flypy" to "小鹤双拼", "double_pinyin_flypy_14" to "小鹤双拼·14键",
            "lince_flypy" to "导入方案"
        )
        val calls = mutableListOf<Pair<String, Long>>()
        val flow = MutableSharedFlow<FcitxEvent<*>>()
        fun settings() = RimeSwitchSettings(11, DirectRimeStatusMenu.build(
            DirectRimeStatusMenu.State(selected, choices.single { it.first == selected }.second, false),
            choices, listOf(listOf("prediction", "联想开 → 联想关", "1", "")),
            DirectRimeStatusMenu.Labels("英文", "中文", "猞猁拼音")))
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            when (method.name) {
                "getEventFlow" -> flow
                "getInputSession" -> 11L
                "rimeSwitchSettings" -> settings()
                "updateRimeSchema" -> {
                    selected = args!![0] as String
                    calls += selected to args[1] as Long
                    RimeSwitchUpdate(true, settings())
                }
                else -> error("Unexpected engine operation: ${method.name}")
            }
        } as FcitxAPI
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_SCHEME))
            val fragment = current()
            lateinit var root: View
            fun awaitSelection(value: String, tag: String) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                do {
                    shadowOf(Looper.getMainLooper()).idle()
                    root = fragment.requireView()
                    root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                    root.layout(0, 0, 360, 800)
                    shadowOf(Looper.getMainLooper()).idle()
                    if (selected == value && root.findViewWithTag<View>(tag)?.isSelected == true) return
                    Thread.sleep(10)
                } while (System.nanoTime() < deadline)
                fail("Timed out waiting for selected schema $value")
            }
            awaitSelection("lince", "scheme:lince")
            assertFalse(fragment.findPreference<Preference>("rime_schema_selection") is ListPreference)
            assertTrue("Scheme page must not instantiate a real IME keyboard",
                root.allViews.none { it is org.fcitx.fcitx5.android.input.keyboard.TextKeyboard })
            assertNull(root.findViewWithTag<View>("scheme:double_pinyin_mspy"))
            val carousel = root.findViewWithTag<RecyclerView>("scheme-mode-carousel")!!
            assertEquals(3, carousel.adapter!!.itemCount)
            assertTrue(root.allViews.any { it.javaClass.simpleName == "KeyboardModeThumbnail" })
            assertNotNull(root.findViewWithTag<View>("scheme-mode-pill:lince"))
            carousel.scrollToPosition(2)
            shadowOf(Looper.getMainLooper()).idle()
            val nineKeyMode = carousel.findViewHolderForAdapterPosition(2)?.itemView
                ?: error("Expected the nine-key carousel item to be attached")
            assertTrue(nineKeyMode.performClick())
            awaitSelection("lince_9", "scheme-mode:lince_9")

            assertTrue(root.findViewWithTag<View>("scheme:double_pinyin").performClick())
            awaitSelection("double_pinyin", "scheme:double_pinyin")
            assertEquals(2, carousel.adapter!!.itemCount)
            carousel.scrollToPosition(1)
            shadowOf(Looper.getMainLooper()).idle()
            val fourteenKeyMode = carousel.findViewHolderForAdapterPosition(1)?.itemView
                ?: error("Expected the 14-key carousel item to be attached")
            assertTrue(fourteenKeyMode.performClick())
            awaitSelection("double_pinyin_14", "scheme-mode:double_pinyin_14")

            assertTrue(root.findViewWithTag<View>("scheme:extra:lince_flypy").performClick())
            awaitSelection("lince_flypy", "scheme:extra:lince_flypy")
            assertEquals(0, carousel.adapter!!.itemCount)
            assertEquals(View.GONE, carousel.visibility)
            assertEquals(View.VISIBLE, root.findViewWithTag<View>("scheme-mode-fallback")?.visibility)
            assertEquals(listOf("lince_9" to 11L, "double_pinyin" to 11L,
                "double_pinyin_14" to 11L, "lince_flypy" to 11L), calls)
            assertFalse(root.findViewWithTag<View>("scheme:lince").isSelected)
        }
    }

    @Test fun doublePinyinPreeditSwitchDefaultsOffAndUsesTheExistingOwnerAndSearchDestination() {
        var expanded = false
        val flow = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 8)
        val changes = mutableListOf<Pair<RimeSwitchTarget, Boolean>>()
        fun settings() = RimeSwitchSettings(8, DirectRimeStatusMenu.build(
            DirectRimeStatusMenu.State("double_pinyin_flypy", "小鹤双拼", false),
            listOf("double_pinyin_flypy" to "小鹤双拼"),
            listOf(listOf("double_pinyin_preedit", if (expanded) "拼音 → 原码" else "原码 → 拼音",
                if (expanded) "1" else "0", "")), DirectRimeStatusMenu.Labels("英文", "中文", "猞猁拼音")))
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            when (method.name) {
                "getEventFlow" -> flow
                "getInputSession" -> 8L
                "rimeSwitchSettings" -> settings()
                "updateRimeSwitch" -> {
                    changes += (args!![0] as RimeSwitchTarget) to (args[1] as Boolean)
                    expanded = args[1] as Boolean
                    RimeSwitchUpdate(true, settings())
                }
                else -> error("Unexpected engine operation: ${method.name}")
            }
        } as FcitxAPI
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        page { activity, current ->
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_SCHEME))
            val fragment = current()
            shadowOf(Looper.getMainLooper()).idle()
            val toggle = fragment.findPreference<SwitchPreferenceCompat>("rime_switch_option:double_pinyin_preedit")!!
            assertEquals(activity.getString(R.string.rime_switch_double_pinyin_preedit), toggle.title)
            assertEquals(activity.getString(R.string.rime_switch_double_pinyin_preedit_summary), toggle.summary)
            assertFalse(toggle.isChecked)
            assertTrue(toggle.callChangeListener(true))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!toggle.isChecked && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(toggle.isChecked)
            assertEquals(listOf(RimeSwitchTarget(8, "double_pinyin_flypy", "double_pinyin_preedit") to true), changes)
            val entry = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.rime_switch_double_pinyin_preedit }
            assertEquals(SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_SCHEME), entry.route)
            assertEquals("rime_switches", entry.preferenceKey)
            assertTrue(entry.keywords.contains("原始编码"))
        }
    }

    @Test fun fuzzyPageUsesPreparedYamlAndRetainsWidgetsAcrossMaintenance() {
        val user = temp.newFolder()
        val source = File(user, "lince.schema.yaml").apply {
            writeText("speller:\n  algebra:\n    - 'derive/^l/n/'\n")
        }
        val raw = RawConfig(arrayOf(RawConfig("Current", "rime"), RawConfig("Profiles", "rime"),
            RawConfig("Paths", "rime|${user.canonicalPath}")))
        val flow = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 8)
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, _ ->
            when (method.name) {
                "getEventFlow" -> flow
                "getInputSession" -> 8L
                "rimeSwitchSettings" -> null
                "getAddonSubConfig" -> raw
                else -> error("Unexpected engine operation: ${method.name}")
            }
        } as FcitxAPI
        var configGate: CompletableDeferred<Unit>? = null
        var gatedReads = 0
        val gatedApi = object : FcitxAPI by api {
            override suspend fun getAddonSubConfig(addon: String, path: String): RawConfig {
                configGate?.let { gatedReads++; it.await() }
                return raw
            }
        }
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(gatedApi))
        page(resumed = true) { activity, current ->
            val model = ViewModelProvider(activity)[MainViewModel::class.java]
            val preloadDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (model.rimeFiles.peek() == null && System.nanoTime() < preloadDeadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            val prepared = requireNotNull(model.rimeFiles.peek()) { "Settings entry must prepare YAML before navigation" }
            configGate = CompletableDeferred()
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.LinceInputSettings("initials"))
            val fragment = current()
            fun option() = fragment.findPreference<SwitchPreferenceCompat>("lince_fuzzy_l_n")!!
            fun awaitUi(condition: () -> Boolean) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                do {
                    shadowOf(Looper.getMainLooper()).idle()
                    if (condition()) return
                    Thread.sleep(10)
                } while (System.nanoTime() < deadline)
                fail("Timed out waiting for YAML state: ${fragment.findPreference<Preference>("lince_scope")?.summary}")
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Cached values must wait for background validation before accepting toggles", option().isEnabled)
            assertEquals(1, gatedReads)
            val original = option()
            assertTrue(original.isChecked)
            assertSame(prepared, model.rimeFiles.peek())
            val adapter = fragment.listView.adapter!!
            var notifications = 0
            val observer = object : RecyclerView.AdapterDataObserver() {
                override fun onChanged() { notifications++ }
                override fun onItemRangeChanged(positionStart: Int, itemCount: Int) { notifications++ }
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { notifications++ }
                override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { notifications++ }
            }
            adapter.registerAdapterDataObserver(observer)
            configGate!!.complete(Unit)
            configGate = null
            awaitUi { ReflectionHelpers.getField<kotlinx.coroutines.Job?>(fragment, "validationJob") == null }
            shadowOf(Looper.getMainLooper()).idle()
            adapter.unregisterAdapterDataObserver(observer)
            assertTrue("Background validation must enable cached options once confirmed", option().isEnabled)
            assertSame(original, option())
            assertTrue(flow.tryEmit(FcitxEvent.RimeSettingsEvent(false)))
            awaitUi { !option().isEnabled }
            assertTrue(option().isChecked)
            source.writeText("speller:\n  algebra:\n    - 'derive/^n/l/'\n")
            assertTrue(flow.tryEmit(FcitxEvent.RimeSettingsEvent(true)))
            awaitUi { option().isEnabled && !option().isChecked }
            assertSame(original, option())
            assertNotSame(prepared, model.rimeFiles.peek())
        }
    }

    @Test fun freshBehaviorPageDefaultsToMediumAndDoesNotExposeDistances() = page { activity, current ->
        val preferences = AppPrefs.getInstance().keyboard
        val key = preferences.strokeGestureSensitivity.key
        val storage = preferences.strokeGestureSensitivity.sharedPreferences
        val previous = storage.all[key]
        try {
            assertTrue(storage.edit().remove(key).commit())
            assertEquals(StrokeGestureSensitivityLevel.MEDIUM, preferences.strokeGestureSensitivity.getValue())
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR))
            val sensitivity = requireNotNull((current() as KeyboardGroupFragment)
                .findPreference<ListPreference>(key))
            assertEquals("MEDIUM", sensitivity.value)
            assertEquals(listOf("低", "中", "高"), sensitivity.entries.toList())
            assertEquals("中", sensitivity.summary.toString())
            assertFalse(sensitivity.summary.toString().contains("dp"))
            assertFalse(sensitivity.summary.toString().any(Char::isDigit))
            assertNull(sensitivity.dialogMessage)
        } finally {
            val editor = storage.edit()
            when (previous) {
                null -> editor.remove(key)
                is String -> editor.putString(key, previous)
                else -> error("Unexpected sensitivity fixture type: ${previous.javaClass.simpleName}")
            }
            assertTrue(editor.commit())
        }
    }

    @Test fun behaviorPagePlacesSensitivityDirectlyBelowTheStrokeSwitchWithThreeChoices() = page { activity, current ->
        val preferences = AppPrefs.getInstance().keyboard
        val oldEnabled = preferences.strokeGestureEnabled.getValue()
        val oldSensitivity = preferences.strokeGestureSensitivity.getValue()
        try {
            preferences.strokeGestureEnabled.setValue(true)
            preferences.strokeGestureSensitivity.setValue(StrokeGestureSensitivityLevel.HIGH)
            val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.navController.navigate(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR))
            val behavior = current() as KeyboardGroupFragment
            val entries = behavior.preferenceScreen.entries()
            val switchIndex = entries.indexOfFirst { it.key == preferences.strokeGestureEnabled.key }
            assertTrue(switchIndex >= 0)
            val sensitivity = entries[switchIndex + 1] as ListPreference
            assertEquals(preferences.strokeGestureSensitivity.key, sensitivity.key)
            assertSame(preferences.strokeGestureSensitivity.sharedPreferences, sensitivity.sharedPreferences)
            assertEquals(listOf("低", "中", "高"), sensitivity.entries.toList())
            assertEquals(listOf("LOW", "MEDIUM", "HIGH"), sensitivity.entryValues.toList())
            assertEquals(StrokeGestureSensitivityLevel.HIGH, preferences.strokeGestureSensitivity.getValue())
            assertEquals("HIGH", requireNotNull(sensitivity.sharedPreferences)
                .getString(preferences.strokeGestureSensitivity.key, null))
            assertTrue(sensitivity.isEnabled)
            val strokeSwitch = entries[switchIndex] as SwitchPreferenceCompat
            assertNull(strokeSwitch.summary)
            assertNull(sensitivity.dialogMessage)
            assertEquals("高", sensitivity.summary.toString())
        } finally {
            preferences.strokeGestureEnabled.setValue(oldEnabled)
            preferences.strokeGestureSensitivity.setValue(oldSensitivity)
        }
    }

    @Test fun sensitivityListDialogWritesThroughAndReopenedPageKeepsValueAfterToggling() = page { activity, current ->
        val preferences = AppPrefs.getInstance().keyboard
        val oldEnabled = preferences.strokeGestureEnabled.getValue()
        val oldSensitivity = preferences.strokeGestureSensitivity.getValue()
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        fun openBehavior(): KeyboardGroupFragment {
            host.navController.navigate(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR))
            return current() as KeyboardGroupFragment
        }
        try {
            preferences.strokeGestureEnabled.setValue(true)
            preferences.strokeGestureSensitivity.setValue(StrokeGestureSensitivityLevel.MEDIUM)
            val behavior = openBehavior()
            val sensitivity = requireNotNull(behavior.findPreference<ListPreference>(preferences.strokeGestureSensitivity.key))
            assertSame(preferences.strokeGestureSensitivity.sharedPreferences, sensitivity.sharedPreferences)
            val dialogManager = behavior.parentFragmentManager
            val dialogTag = behavior.javaClass.name
            assertNull("A previous preference dialog must not block this click",
                dialogManager.findFragmentByTag(dialogTag))
            sensitivity.performClick()
            // MyPreferenceFragment uses the page's class name and commits show() asynchronously.
            // Finish this page's transaction; a global latest dialog may be null or unrelated.
            dialogManager.executePendingTransactions()
            shadowOf(Looper.getMainLooper()).idle()
            val dialogFragment = requireNotNull(dialogManager.findFragmentByTag(dialogTag)
                as? MyListPreferenceDialogFragment) { "Sensitivity list dialog was not created" }
            try {
                assertSame("The dialog must belong to the clicked sensitivity preference",
                    sensitivity, dialogFragment.preference)
                val dialog = requireNotNull(dialogFragment.dialog as? AlertDialog) {
                    "Sensitivity list dialog must create an AppCompat AlertDialog"
                }
                assertTrue("Sensitivity list dialog must be showing", dialog.isShowing)
                assertNull(sensitivity.dialogMessage)
                val messageView = dialog.findViewById<TextView>(android.R.id.message)
                assertTrue("Sensitivity choices must not show an explanation", messageView?.text.isNullOrEmpty())
                assertEquals(1, dialog.listView.checkedItemPosition)
                assertTrue("Selecting low sensitivity must be handled",
                    dialog.listView.performItemClick(null, 0, 0L))
                shadowOf(Looper.getMainLooper()).idle()
                dialogManager.executePendingTransactions()
                assertFalse("Selecting a choice must close the sensitivity dialog", dialog.isShowing)
                assertNull("The selected dialog must be removed", dialogManager.findFragmentByTag(dialogTag))
                assertEquals(StrokeGestureSensitivityLevel.LOW, preferences.strokeGestureSensitivity.getValue())
                assertEquals("LOW", requireNotNull(sensitivity.sharedPreferences)
                    .getString(preferences.strokeGestureSensitivity.key, null))
                assertEquals("LOW", sensitivity.value)
                assertEquals("低", sensitivity.summary.toString())
            } finally {
                dialogFragment.dismiss()
                dialogManager.executePendingTransactions()
                shadowOf(Looper.getMainLooper()).idle()
            }

            val switch = requireNotNull(behavior.findPreference<SwitchPreferenceCompat>(preferences.strokeGestureEnabled.key))
            switch.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(preferences.strokeGestureEnabled.getValue())
            assertFalse(sensitivity.isEnabled)
            assertEquals(StrokeGestureSensitivityLevel.LOW, preferences.strokeGestureSensitivity.getValue())
            switch.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(preferences.strokeGestureEnabled.getValue())
            assertTrue(sensitivity.isEnabled)
            assertEquals(StrokeGestureSensitivityLevel.LOW, preferences.strokeGestureSensitivity.getValue())

            assertTrue(host.navController.popBackStack())
            current()
            val reopened = requireNotNull(openBehavior()
                .findPreference<ListPreference>(preferences.strokeGestureSensitivity.key))
            assertNotSame(sensitivity, reopened)
            assertSame(preferences.strokeGestureSensitivity.sharedPreferences, reopened.sharedPreferences)
            assertEquals(StrokeGestureSensitivityLevel.LOW, preferences.strokeGestureSensitivity.getValue())
            assertEquals("LOW", requireNotNull(reopened.sharedPreferences)
                .getString(preferences.strokeGestureSensitivity.key, null))
            assertEquals("LOW", reopened.value)
            assertEquals("低", reopened.summary.toString())
            assertTrue(reopened.isEnabled)
        } finally {
            preferences.strokeGestureEnabled.setValue(oldEnabled)
            preferences.strokeGestureSensitivity.setValue(oldSensitivity)
        }
    }

    @Test fun homeHasRedeployLeftOfKeyboardTestAndSchemeSelectionFirst() = page { activity, current ->
        val home = current() as MainFragment
        val homeEntries = home.preferenceScreen.entries()
        assertEquals(listOf("settings_search", NotificationPermissionCardPreference.KEY, "app_update_card"),
            homeEntries.take(3).map { it.key })
        assertEquals(activity.getString(R.string.settings_home_category_daily), homeEntries[3].title)
        val menu = home.requireView().findViewById<MaterialToolbar>(R.id.toolbar).menu
        assertEquals(2, menu.size())
        assertEquals(R.id.rime_redeploy_entry, menu.getItem(0).itemId)
        assertTrue((menu.getItem(0) as MenuItemImpl).requiresActionButton())
        val basic = home.preferenceScreen.find(activity.getString(R.string.settings_home_category_daily)) as PreferenceGroup
        assertEquals("日常输入", basic.title)
        assertEquals(listOf(R.string.settings_group_scheme, R.string.settings_group_input,
            R.string.settings_group_ai, R.string.keyboard_category_voice).map(activity::getString),
            basic.entries().map { it.title })
        val keyboardAppearance = home.preferenceScreen.find(activity.getString(
            R.string.settings_home_category_keyboard_appearance)) as PreferenceGroup
        assertEquals(listOf(R.string.settings_group_keyboard, R.string.settings_group_appearance,
            R.string.settings_group_convenience).map(activity::getString), keyboardAppearance.entries().map { it.title })
        assertEquals(activity.getString(R.string.settings_group_scheme), basic.entries().first().title)
        val testInput = menu.getItem(1)
        assertEquals(R.id.keyboard_test_entry, testInput.itemId)
        assertTrue(testInput.isVisible && testInput.isEnabled)
        assertTrue((testInput as MenuItemImpl).requiresActionButton())
        val more = home.preferenceScreen.find(activity.getString(R.string.settings_home_category_more)) as PreferenceGroup
        assertEquals(listOf(R.string.settings_group_data, R.string.stats_title,
            R.string.settings_group_advanced, R.string.about).map(activity::getString), more.entries().map { it.title })
        assertEquals(activity.getString(R.string.about), more.entries().last().title)
        assertFalse(more.entries().any { it.title == activity.getString(R.string.faq) || it.title == activity.getString(R.string.developer) })
    }

    @Test fun homeEnhancementAndVoiceReuseExistingDestinations() = page { activity, current ->
        val home = current() as MainFragment
        home.preferenceScreen.find(activity.getString(R.string.settings_group_ai)).performClick()
        val enhancement = current() as SettingsGroupFragment
        enhancement.preferenceScreen.find(activity.getString(R.string.lince_model_title)).performClick()
        assertTrue(current() is org.fcitx.fcitx5.android.ui.main.settings.behavior.LinceInputSettingsFragment)
        val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
        host.navController.popBackStack(SettingsRoute.Index, false)
        current().preferenceScreen.find(activity.getString(R.string.keyboard_category_voice)).performClick()
        assertTrue(current() is KeyboardGroupFragment)
        assertTrue(SettingsSearchIndex.filter(activity, SettingsSearchIndex.entries(activity), "智能增强")
            .any { it.route == SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_AI) })
        host.navController.popBackStack(SettingsRoute.Index, false)
        current().preferenceScreen.find(activity.getString(R.string.stats_title)).performClick()
        assertEquals(org.fcitx.fcitx5.android.ui.main.stats.InputStatsActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className)
    }

    @Test fun homeSearchKeepsFocusAndBackRestoresAllThreeGroups() = page(resumed = true) { activity, current ->
        val home = current() as MainFragment
        assertEquals("settings_search", home.preferenceScreen.getPreference(0).key)
        assertEquals(NotificationPermissionCardPreference.KEY, home.preferenceScreen.getPreference(1).key)
        assertEquals("app_update_card", home.preferenceScreen.getPreference(2).key)
        assertEquals(activity.getString(R.string.settings_home_category_daily),
            home.preferenceScreen.getPreference(3).title)
        val search = home.findPreference<org.fcitx.fcitx5.android.ui.main.settings.search.SettingsSearchPreference>(
            "settings_search")!!
        val adapter = PreferenceGroupAdapter(home.preferenceScreen)
        val holder = adapter.onCreateViewHolder(FrameLayout(home.requireContext()), adapter.getItemViewType(0))
        adapter.onBindViewHolder(holder, 0)
        val input = holder.itemView.findViewById<android.widget.EditText>(R.id.settings_search_input)
        input.requestFocus()
        input.setText("候选")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(home.findPreference<Preference>(NotificationPermissionCardPreference.KEY)!!.isVisible)
        assertFalse(home.findPreference<Preference>("app_update_card")!!.isVisible)
        adapter.onBindViewHolder(holder, 0)
        assertEquals("候选", input.text.toString())
        assertTrue(input.hasFocus())
        assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
        activity.onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(search.hasQuery)
        assertFalse(input.hasFocus())
        assertEquals(3, home.preferenceScreen.entries().filterIsInstance<PreferenceCategory>()
            .count { it.isVisible && it.title != null })
        input.setText("   ")
        assertFalse(search.hasQuery)
    }

    @Test
    @Config(sdk = [35])
    fun legacyNotificationOptOutDoesNotDismissTheNewHomeCard() {
        val oldNeedNotifications = navigationStorage.getBoolean("need_notifications", true)
        val oldCardDismissed = navigationStorage.getBoolean("notification_permission_card_dismissed", false)
        try {
            assertTrue(navigationStorage.edit()
                .putBoolean("need_notifications", false)
                .putBoolean("notification_permission_card_dismissed", false)
                .commit())
            page { _, current ->
                val home = current() as MainFragment
                assertFalse(AppPrefs.getInstance().internal.needNotifications.getValue())
                assertFalse(AppPrefs.getInstance().internal.notificationPermissionCardDismissed.getValue())
                assertTrue(home.findPreference<Preference>(NotificationPermissionCardPreference.KEY)!!.isVisible)
            }
        } finally {
            assertTrue(navigationStorage.edit()
                .putBoolean("need_notifications", oldNeedNotifications)
                .putBoolean("notification_permission_card_dismissed", oldCardDismissed)
                .commit())
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
    fun homeHeaderFollowsActualAppBarAndKeepsMenusReachableInBothDirections() {
        val app = RuntimeEnvironment.getApplication()
        val original = org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences.read(app)
        data class Preview(val dark: Boolean, val scale: Float, val width: Int, val rtl: Boolean)
        try {
            for ((dark, scale, width, rtl) in listOf(
                Preview(false, 1f, 360, false), Preview(true, 1f, 360, false),
                Preview(false, 1.5f, 300, true))) {
                RuntimeEnvironment.setFontScale(scale)
                org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences.save(app, original.copy(
                    mode = if (dark) "dark" else "light", palette = "sea_salt", followKeyboardTheme = false))
                page { activity, current ->
                    val home = current() as MainFragment
                    val root = home.requireView()
                    root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    fun layoutPage() {
                        repeat(4) {
                            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
                            root.layout(0, 0, width, 800)
                            shadowOf(Looper.getMainLooper()).idle()
                        }
                    }
                    val bar = root.findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.app_bar)
                    val header = root.findViewById<SettingsHomeHeader>(R.id.settings_home_header)
                    val icon = root.findViewById<View>(R.id.settings_home_icon)
                    val burst = root.findViewById<View>(R.id.settings_home_burst)
                    val subtitle = root.findViewById<View>(R.id.settings_home_subtitle)
                    val updateHint = root.findViewById<TextView>(R.id.settings_home_update_hint)
                    val toolbar = root.findViewById<MaterialToolbar>(R.id.toolbar)
                    fun capture(state: String) {
                        System.getenv("UI_POLISH_PREVIEW_DIR")?.let { directory ->
                            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height,
                                android.graphics.Bitmap.Config.ARGB_8888)
                            root.draw(android.graphics.Canvas(bitmap))
                            File(directory, "home-$dark-$scale-$rtl-$state.png").apply { parentFile.mkdirs() }
                                .outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                            bitmap.recycle()
                        }
                    }
                    layoutPage()
                    assertTrue(bar.totalScrollRange > 0)
                    assertEquals(1f, icon.scaleX, 0.01f)
                    assertEquals(1f, subtitle.alpha, 0.01f)
                    val updateHintRes = if (org.fcitx.fcitx5.android.ui.main.update.AppUpdateCoordinator.checksEnabled)
                        R.string.settings_home_update_hint_idle else R.string.settings_home_update_hint_disabled
                    assertEquals(activity.getString(updateHintRes), updateHint.text)
                    header.setCheckingUpdates(true)
                    val checkingHintRes = if (org.fcitx.fcitx5.android.ui.main.update.AppUpdateCoordinator.checksEnabled)
                        R.string.settings_home_update_hint_checking else R.string.settings_home_update_hint_disabled
                    assertEquals(activity.getString(checkingHintRes), updateHint.text)
                    header.setCheckingUpdates(false)
                    assertNull(toolbar.navigationIcon)
                    capture("expanded")
                    header.onOffsetChanged(bar, -bar.totalScrollRange / 2)
                    assertTrue(icon.scaleX > 36f / 104f && icon.scaleX < 1f)
                    assertTrue(burst.rotation > 0f && burst.rotation < 32f)
                    bar.setExpanded(false, false)
                    layoutPage()
                    assertEquals(36f / 104f, icon.scaleX, 0.01f)
                    assertEquals(32f, burst.rotation, 0.01f)
                    assertEquals(0f, subtitle.alpha, 0.01f)
                    assertEquals(subtitle.alpha, updateHint.alpha, 0.01f)
                    val title = root.findViewById<TextView>(R.id.settings_home_title)
                    assertTrue(title.translationY >= 0f)
                    assertTrue(title.translationY + title.height * title.scaleY <= toolbar.height)
                    assertEquals(2, toolbar.menu.size())
                    assertTrue(toolbar.menu.getItem(0).isVisible && toolbar.menu.getItem(1).isVisible)
                    capture("collapsed")
                    bar.setExpanded(true, false)
                    layoutPage()
                    assertEquals(1f, icon.scaleX, 0.01f)
                    assertEquals(1f, subtitle.alpha, 0.01f)
                    assertEquals(1f, updateHint.alpha, 0.01f)
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences.save(app, original)
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(sdk = [35], qualifiers = "mdpi")
    fun softBurstUsesBothLauncherBackgroundsAndLeavesCornersTransparent() = page { activity, _ ->
        for ((resource, color) in listOf(R.drawable.ic_launcher_background to 0xff76b897.toInt(),
            R.drawable.ic_launcher_background_debug to 0xffe89d71.toInt())) {
            val bitmap = android.graphics.Bitmap.createBitmap(120, 120, android.graphics.Bitmap.Config.ARGB_8888)
            val drawable = SoftBurstDrawable(requireNotNull(activity.getDrawable(resource)))
            drawable.setBounds(0, 0, 120, 120)
            drawable.draw(android.graphics.Canvas(bitmap))
            assertEquals(color, bitmap.getPixel(60, 60))
            assertEquals(android.graphics.Color.TRANSPARENT, bitmap.getPixel(0, 0))
            bitmap.recycle()
        }
    }

    @Test fun keyboardEntriesHaveTwoSectionsWithoutCustomLayoutEntrances() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_keyboard)).performClick()
        val groups = current().preferenceScreen.entries().filterIsInstance<PreferenceGroup>()
        assertEquals(listOf(R.string.keyboard_section_layout, R.string.keyboard_section_interaction).map(activity::getString), groups.map { it.title })
        assertEquals(listOf(2, 3), groups.map { it.preferenceCount })
        assertEquals("键盘", current().requireView().findViewById<MaterialToolbar>(R.id.toolbar).title)
        assertNull(current().findPreference<Preference>("editors_category"))
        val hiddenTitles = setOf(R.string.keyboard_category_editors, R.string.edit_text_keyboard_layout,
            R.string.text_keyboard_layout_manage_title, R.string.numeric_layout_override_title,
            R.string.edit_popup_preset, R.string.web_editor_bridge_title)
        assertFalse(SettingsSearchIndex.entries(activity).any { it.titleRes in hiddenTitles })
        groups.first().entries().first().performClick()
        assertTrue(current() is KeyboardGroupFragment)
    }

    @Test fun aboutExplainsDestinationsAndSeparatesSourcesWithoutRetiredHelpEntries() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.about)).performClick()
        val about = current() as AboutFragment
        val version = about.preferenceScreen.find(activity.getString(R.string.version)) as PreferenceGroup
        assertFalse(version.entries().any { it.title == "检查更新" })
        assertEquals(Const.versionName, about.findPreference<Preference>("current_version")?.summary.toString())
        assertFalse(SettingsSearchIndex.entries(activity).any {
            it.title(activity) == "检查更新" && it.route == SettingsRoute.About
        })
        assertNull(shadowOf(activity).nextStartedActivity)
        val foundations = about.preferenceScreen.find(activity.getString(R.string.about_open_source_foundations)) as PreferenceGroup
        assertTrue(foundations.entries().map { it.title }.containsAll(listOf("librime", "OpenCC", "rime-prelude",
            "rime-lince / 雾凇拼音", "melt_eng / radical_pinyin", "Material Icons / Material Symbols")))
        foundations.find(activity.getString(R.string.about_offline_spdx)).performClick()
        val spdx = requireNotNull(ShadowDialog.getLatestDialog()) as AlertDialog
        assertTrue((0 until spdx.listView.adapter.count).map { spdx.listView.adapter.getItem(it).toString() }
            .any { it == "Apache-2.0.txt" })
        spdx.dismiss()
        val entries = about.preferenceScreen.entries()
        assertFalse(entries.any { it.title == activity.getString(R.string.direct_rime_about_guide) ||
            it.title == activity.getString(R.string.faq) })
        val engine = about.preferenceScreen.find(activity.getString(R.string.direct_rime_about_engine))
        assertTrue(engine.summary.toString().contains("librime"))
        engine.performClick()
        assertEquals("https://github.com/rime/librime", shadowOf(activity).nextStartedActivity.data.toString())
        about.preferenceScreen.find("作者").performClick()
        assertEquals("https://github.com/LIPiston", shadowOf(activity).nextStartedActivity.data.toString())
        val sources = about.preferenceScreen.find(activity.getString(R.string.source_code)) as PreferenceGroup
        sources.find("猞猁拼音 Android").performClick()
        assertEquals(Const.githubRepo, shadowOf(activity).nextStartedActivity.data.toString())
        sources.find("雾凇拼音 / rime-ice").performClick()
        assertEquals("https://github.com/iDvel/rime-ice", shadowOf(activity).nextStartedActivity.data.toString())
        val credits = about.preferenceScreen.find(activity.getString(R.string.direct_rime_about_credits)) as PreferenceGroup
        assertEquals("初版纠错参考 CyIME 等已有输入法；全拼纠错思路及 14 键编码与滑动约定；中文纠错对照见 CJIME",
            credits.find("CyIME").summary.toString())
        assertEquals("第二版纠错思路参考致谢；未移植代码、词典或个人触点学习",
            credits.find("Ifboard").summary.toString())
        for ((title, url) in listOf(
            "CJIME" to "https://github.com/onlyjco/CJIME",
            "CyIME" to "https://github.com/Cyletix/CyIME",
            "Ifboard" to "https://github.com/Wlaina/Ifboard",
            "清简 / qingjian" to "https://github.com/qingjian-team/qingjian",
            "ACL 2000 · 统计拼音输入" to "https://aclanthology.org/P00-1031/",
            "ACL 2014 · 联合图模型" to "https://aclanthology.org/P14-1142/",
            "MobileHCI 2022 · Gboard 空间模型" to "https://research.google/pubs/spatial-model-personalization-in-gboard/",
            "EMNLP 2024 · Gboard 解码器" to "https://aclanthology.org/2024.emnlp-industry.93/",
            "CHIME · IJCAI 2011" to "https://www.ijcai.org/Abstract/11/424",
            "KNPTC" to "https://arxiv.org/abs/1805.00741",
        )) {
            credits.find(title).performClick()
            assertEquals(url, shadowOf(activity).nextStartedActivity.data.toString())
        }
        for (title in listOf("ACL 2000 · 统计拼音输入", "ACL 2014 · 联合图模型",
            "MobileHCI 2022 · Gboard 空间模型", "EMNLP 2024 · Gboard 解码器")) {
            assertTrue(credits.find(title).summary.toString().endsWith("；第三版纠错参考，未移植模型或数据"))
        }
        credits.find("完整致谢与参考说明").performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
        val notice = requireNotNull(ShadowDialog.getLatestDialog())
        val noticeBody = requireNotNull(notice.findViewById<TextView>(android.R.id.message)).text.toString()
        assertTrue(noticeBody.contains("CHIME"))
        assertTrue(noticeBody.contains("CJIME"))
        assertTrue(noticeBody.contains("初版纠错参考了 CyIME 等已有输入法"))
        assertTrue(noticeBody.contains("第二版纠错参考"))
        assertTrue(noticeBody.contains("A New Statistical Approach To Chinese Pinyin Input"))
        assertTrue(noticeBody.contains("A Joint Graph Model for Pinyin-to-Chinese Conversion with Typo Correction"))
        assertTrue(noticeBody.contains("Spatial Model Personalization in Gboard"))
        assertTrue(noticeBody.contains("Neural Search Space in Gboard Decoder"))
        notice.dismiss()
        val privacy = sources.find(activity.getString(R.string.privacy_policy))
        assertTrue(privacy.summary.toString().contains("离线"))
        privacy.performClick()
        assertNull(shadowOf(activity).nextStartedActivity)
        val policy = requireNotNull(ShadowDialog.getLatestDialog())
        val body = requireNotNull(policy.findViewById<TextView>(android.R.id.message)).text.toString()
        assertTrue(body.contains("猞猁拼音隐私政策"))
        assertTrue(body.contains("记录剪贴板历史"))
        assertTrue(body.contains("WebDAV"))
        assertTrue(body.contains("外部 Android 语音服务"))
        assertFalse(body.contains("维护中"))
        policy.dismiss()
        assertFalse(SettingsSearchIndex.entries(activity).any { it.titleRes == R.string.faq })
    }

    @Test fun developerOpensFromAdvanced() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_advanced)).performClick()
        val advanced = current() as AdvancedSettingsFragment
        advanced.preferenceScreen.find(activity.getString(R.string.developer)).performClick()
        val developer = current() as DeveloperFragment
        val assistance = developer.preferenceScreen.find("帮帮猞猁") as PreferenceGroup
        val enabled = assistance.find(activity.getString(R.string.correction_usage_enabled)) as SwitchPreferenceCompat
        assertFalse(enabled.isChecked)
        assertFalse(enabled.isPersistent)
        assistance.find(activity.getString(R.string.correction_usage_export))
        assistance.find(activity.getString(R.string.correction_usage_clear))
        assertFalse(enabled.callChangeListener(true))
        val consent = requireNotNull(ShadowDialog.getLatestDialog()) as AlertDialog
        assertTrue(consent.findViewById<TextView>(android.R.id.message)!!.text.contains("私人内容"))
        consent.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertFalse(enabled.isChecked)

        val shortEnabled = assistance.find(activity.getString(R.string.short_session_capture_enabled)) as SwitchPreferenceCompat
        assertFalse(shortEnabled.isChecked)
        assertFalse(shortEnabled.isPersistent)
        assistance.find(activity.getString(R.string.short_session_capture_sessions))
        val shortExport = assistance.find(activity.getString(R.string.short_session_capture_export_all))
        assistance.find(activity.getString(R.string.short_session_capture_clear))
        assertFalse(shortEnabled.callChangeListener(true))
        val shortConsent = requireNotNull(ShadowDialog.getLatestDialog()) as AlertDialog
        assertTrue(shortConsent.findViewById<TextView>(android.R.id.message)!!.text.contains("手动关闭"))
        shortConsent.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertFalse(shortEnabled.isChecked)
        shortExport.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val exportWarning = requireNotNull(ShadowDialog.getLatestDialog()) as AlertDialog
        assertTrue(exportWarning.findViewById<TextView>(android.R.id.message)!!.text.contains("个人聊天"))
        exportWarning.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
    }

    @Test fun engineCompatibilityAndDiagnosticsAreGroupedAndKeepTheRiskNote() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_advanced)).performClick()
        val screen = current().preferenceScreen
        val groups = screen.entries().filterIsInstance<PreferenceCategory>()
        assertEquals(listOf(R.string.rime_settings_group, R.string.engine_section_compatibility,
            R.string.engine_section_diagnostics).map(activity::getString), groups.map { it.title })
        val category = groups.first()
        assertEquals(listOf(activity.getString(R.string.rime_settings), activity.getString(R.string.wanxiang_group)),
            category.entries().map { it.title })
        assertEquals(activity.getString(R.string.developer), groups.last().entries().single().title)
        assertEquals(AppPrefs.getInstance().advanced.managedPreferencesUi.map { it.key },
            groups[1].entries().map { it.key })
        assertEquals("引擎与高级", current().requireView().findViewById<MaterialToolbar>(R.id.toolbar).title)
        val adapter = PreferenceGroupAdapter(screen)
        val position = adapter.getPreferenceAdapterPosition(category)
        val holder = adapter.onCreateViewHolder(FrameLayout(current().requireContext()), adapter.getItemViewType(position))
        adapter.onBindViewHolder(holder, position)
        val summary = holder.itemView.findViewById<TextView>(android.R.id.summary)
        assertEquals(View.VISIBLE, summary.visibility)
        assertEquals(activity.getString(R.string.rime_settings_compatibility), summary.text.toString())
        assertTrue(summary.maxLines > 1)
        assertFalse(holder.itemView.isClickable)
    }

    @Test fun customSchemeUpdateIsTheOnlyEntryInTheUpdateGroup() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_advanced)).performClick()
        current().preferenceScreen.find(activity.getString(R.string.wanxiang_group)).performClick()
        val group = current() as RimeSchemeUpdatesFragment
        assertEquals(listOf(activity.getString(R.string.scheme_update_title)), group.preferenceScreen.entries().map { it.title })
        assertFalse(SettingsSearchIndex.entries(activity).any { it.titleRes == R.string.wanxiang_update })
        group.preferenceScreen.entries().single().performClick()
        assertEquals(org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeUpdateActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className)
        val indexed = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.scheme_update_title }
        assertEquals(org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeUpdateActivity::class.java, indexed.activityClass)
    }

    @Test fun homeStartsWithDailyAdjustmentsAndEngineSettingsLiveInAdvanced() = page { activity, current ->
        val categories = current().preferenceScreen.entries().filterIsInstance<PreferenceGroup>()
        assertEquals(activity.getString(R.string.settings_home_category_daily), categories.first().title)
        assertFalse(current().preferenceScreen.entries().any { it.title == activity.getString(R.string.rime_settings) })
        current().preferenceScreen.find(activity.getString(R.string.settings_group_advanced)).performClick()
        current().preferenceScreen.find(activity.getString(R.string.rime_settings))
    }

    private fun rimePage(raw: RawConfig, block: (MainActivity, InputMethodConfigFragment) -> Unit) {
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            when (method.name) {
                "getImConfig" -> {
                    assertEquals("rime", args!![0])
                    raw
                }
                else -> error("Unexpected engine read: ${method.name}")
            }
        } as FcitxAPI
        FcitxDaemonTestShadow.install(SettingsNavigationDaemonDelegate(api))
        page { activity, current ->
            current().preferenceScreen.find(activity.getString(R.string.settings_group_advanced)).performClick()
            current().preferenceScreen.find(activity.getString(R.string.rime_settings)).performClick()
            val rime = current() as InputMethodConfigFragment
            shadowOf(Looper.getMainLooper()).idle()
            block(activity, rime)
        }
    }

    @Test fun engineVariantsOpensFromRimeSettingsWhenConfigurationIsUnavailable() = rimePage(RawConfig()) { activity, rime ->
        val variants = rime.preferenceScreen.findPreference<Preference>("rime_engine_variants")!!
        assertSame(variants, rime.preferenceScreen.entries().first { it.key == "rime_engine_variants" })
        rime.preferenceScreen.find(activity.getString(R.string.direct_rime_config_unavailable))
        variants.performClick()
        assertEquals(RimeEngineManagerActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
    }

    @Test fun engineVariantsRemainsReachableWhenConfigurationProtocolIsNewer() {
        val raw = RawConfig(arrayOf(
            RawConfig("cfg", emptyArray()),
            RawConfig("desc", arrayOf(RawConfig("External", "fcitx://test?app_proto=999")))
        ))
        rimePage(raw) { activity, rime ->
            assertEquals(activity.getString(R.string.rime_engine_variants_title), rime.preferenceScreen.findPreference<Preference>("rime_engine_variants")!!.title)
            rime.preferenceScreen.find(activity.getString(R.string.config_protocol_not_supported_title))
            rime.preferenceScreen.findPreference<Preference>("rime_engine_variants")!!.performClick()
            assertEquals(RimeEngineManagerActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
        }
    }

    @Test fun engineVariantsPrecedesNativeSettingsAndPasswordSwitch() {
        val raw = RawConfig(arrayOf(
            RawConfig("cfg", arrayOf(RawConfig("NativeOption", false))),
            RawConfig("desc", arrayOf(RawConfig("Rime", arrayOf(RawConfig("NativeOption", arrayOf(
                RawConfig("Type", "Boolean"), RawConfig("Description", "Engine option")
            ))))))
        ))
        rimePage(raw) { activity, rime ->
            assertEquals(listOf(activity.getString(R.string.direct_rime_preedit_mode),
                activity.getString(R.string.rime_engine_variants_title),
                "Engine option",
                activity.getString(R.string.use_single_rime_session),
                activity.getString(R.string.start_in_chinese_mode),
                activity.getString(R.string.allow_ime_in_password_fields)),
                rime.preferenceScreen.entries().map { it.title })
            assertNull(rime.preferenceScreen.findPreference<Preference>("webdav_sync"))
        }
    }

    @Test
    @Config(qualifiers = "en-rUS")
    fun rimeSettingsUseSimplifiedChineseWithEnglishSystemLanguage() {
        val descriptor = DirectRimeConfig(RuntimeEnvironment.getApplication()).describe()
        rimePage(descriptor) { _, rime ->
            val screen = rime.preferenceScreen
            assertEquals("中州韵引擎设置", rime.getPageTitle())
            listOf("启用的输入方案", "用户数据目录", "数据目录管理", "导入中州韵方案 ZIP",
                "重新部署", "同步用户词典").forEach { screen.find(it) }
            val redirect = screen.findPreference<Preference>("preedit_mode_redirect")!!
            assertEquals("编辑器内预编辑", redirect.title)
            assertFalse(redirect is ListPreference)
            redirect.performClick()
            val host = rime.requireActivity().supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
            host.childFragmentManager.executePendingTransactions()
            val page = host.childFragmentManager.primaryNavigationFragment as org.fcitx.fcitx5.android.ui.main.settings.im.PreeditModeFragment
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(page.preferenceScreen)
            val preedit = page.preferenceScreen.find("编辑器内预编辑") as ListPreference
            assertEquals(listOf("不显示", "编码", "候选预览"), preedit.entries.toList())
            assertEquals(listOf("No", "ComposingText", "CommitPreview"), preedit.entryValues.toList())
        }
    }

    @Test fun backupCardActionsOpenTheExistingPickersAndRecoverAfterCancel() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_data)).performClick()
        val backup = current() as DataBackupFragment
        val card = backup.findPreference<Preference>("backup_actions")!!
        val adapter = PreferenceGroupAdapter(backup.preferenceScreen)
        val position = adapter.getPreferenceAdapterPosition(card)
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(position))
        adapter.onBindViewHolder(holder, position)
        val export = holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.backup_export)
        val restore = holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.backup_import)
        export.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val protection = requireNotNull(ShadowDialog.getLatestDialog()) as AlertDialog
        assertEquals(activity.getString(R.string.backup_protected_export),
            protection.findViewById<TextView>(com.google.android.material.R.id.alertTitle)!!.text)
        adapter.onBindViewHolder(holder, position)
        assertFalse(export.isEnabled)
        assertFalse(restore.isEnabled)
        protection.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
    }

    @Test fun backupImportActionOpensTheExistingFilePicker() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_data)).performClick()
        val backup = current() as DataBackupFragment
        val adapter = PreferenceGroupAdapter(backup.preferenceScreen)
        val position = adapter.getPreferenceAdapterPosition(backup.findPreference<Preference>("backup_actions")!!)
        val holder = adapter.onCreateViewHolder(FrameLayout(activity), adapter.getItemViewType(position))
        adapter.onBindViewHolder(holder, position)
        holder.itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.backup_import).performClick()
        assertEquals(Intent.ACTION_GET_CONTENT, shadowOf(activity).nextStartedActivity.action)
    }

    @Test fun userDictionarySyncEntriesLiveUnderDataBackupAndSearchUsesThatPath() = page { activity, current ->
        current().preferenceScreen.find(activity.getString(R.string.settings_group_data)).performClick()
        val backup = current() as DataBackupFragment
        val categories = backup.preferenceScreen.entries().filterIsInstance<PreferenceGroup>()
        assertEquals(listOf(R.string.backup_section_sync, R.string.backup_section_files)
            .map(activity::getString), categories.map { it.title })
        assertEquals(listOf("rime_sync_manual", "rime_sync_interval", "webdav_sync"),
            categories.first().entries().map { it.key })
        assertEquals("userdb_import", categories.last().entries().first().key)
        assertEquals("备份与同步", backup.requireView().findViewById<MaterialToolbar>(R.id.toolbar).title)
        val interval = backup.findPreference<androidx.preference.EditTextPreference>("rime_sync_interval")!!
        assertEquals("6", interval.text)
        assertTrue(interval.summary.toString().contains("5 分钟"))
        assertFalse(interval.callChangeListener("0"))
        assertTrue(interval.callChangeListener("12"))
        assertEquals(12, org.fcitx.fcitx5.android.data.sync.RimeUserSyncScheduler.intervalHours)
        val importer = backup.preferenceScreen.findPreference<Preference>("userdb_import")!!
        assertEquals("userdb.txt导入", importer.title)
        importer.performClick()
        assertEquals(UserDictionaryImportActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className)
        val importIndex = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.userdb_import_title }
        assertEquals(UserDictionaryImportActivity::class.java, importIndex.activityClass)
        assertEquals(listOf(R.string.settings_search_group_android, R.string.settings_group_data,
            R.string.backup_section_files), importIndex.pathRes)
        val webdav = backup.preferenceScreen.findPreference<Preference>("webdav_sync")!!
        assertEquals(activity.getString(R.string.webdav_sync_title), webdav.title)
        webdav.performClick()
        assertEquals(WebDavSyncActivity::class.java.name,
            shadowOf(activity).nextStartedActivity.component?.className)

        val indexed = SettingsSearchIndex.entries(activity).single { it.titleRes == R.string.webdav_sync_title }
        assertEquals(WebDavSyncActivity::class.java, indexed.activityClass)
        assertEquals(
            listOf(R.string.settings_search_group_android, R.string.settings_group_data, R.string.backup_section_sync),
            indexed.pathRes
        )
    }

    @Test fun engineSearchKeepsDirectActivityAndUsesRimeSettingsBreadcrumb() = page { activity, _ ->
        val entries = SettingsSearchIndex.entries(activity)
        val variants = entries.single { it.titleRes == R.string.rime_engine_variants_title }
        val breadcrumb = listOf(R.string.settings_search_group_android,
            R.string.settings_group_advanced, R.string.rime_settings_group, R.string.rime_settings)
        assertEquals(breadcrumb, variants.pathRes)
        assertEquals(RimeEngineManagerActivity::class.java, variants.activityClass)
        assertNull(variants.route)
        assertEquals(breadcrumb, entries.single { it.titleRes == R.string.start_in_chinese_mode }.pathRes)
        assertEquals(breadcrumb, entries.single { it.titleRes == R.string.allow_ime_in_password_fields }.pathRes)
    }


}

/** Navigation and entry placement do not require starting a native input engine. */
private class SettingsNavigationDaemonDelegate(private val api: FcitxAPI? = null) : FcitxDaemonTestDelegate {
    private val idleEvents = MutableSharedFlow<FcitxEvent<*>>()
    override fun connect(name: String): FcitxConnection = object : FcitxConnection {
        override fun <T> runImmediately(block: org.fcitx.fcitx5.android.core.FcitxImmediateState.() -> T): T =
            api?.let { block(it) } ?: block(Proxy.newProxyInstance(FcitxAPI::class.java.classLoader,
                arrayOf(FcitxAPI::class.java)) { _, method, _ ->
                if (method.name == "getEventFlow") idleEvents else error("Unexpected engine read: ${method.name}")
            } as FcitxAPI)
        override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = api?.let { block(it) } ?: awaitCancellation()
        override fun runIfReady(block: suspend FcitxAPI.() -> Unit) {}
        override val lifecycleScope = CoroutineScope(Dispatchers.Unconfined)
    }
    override fun disconnect(name: String) {}
}
