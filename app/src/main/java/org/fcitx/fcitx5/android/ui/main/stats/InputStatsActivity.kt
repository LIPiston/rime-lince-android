/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.stats

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.stats.UvvStatisticsSnapshot
import org.fcitx.fcitx5.android.ui.common.OperationStatusView
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorUi
import java.text.NumberFormat
import java.time.LocalDate

/** Material dashboard over the engine-owned uvv aggregates. This page never records input. */
class InputStatsActivity : SettingsUiActivity() {
    private val connectionName = "UvvStatistics-${java.util.UUID.randomUUID()}"
    private val connection by lazy { FcitxDaemon.connect(connectionName) }
    private lateinit var content: LinearLayout
    private var loading: Job? = null
    private var today = LocalDate.now()
    private var period = 0
    private var schema: String? = null
    private var profile = ""
    private val lengths = listOf(1L, 3L, 30L)
    private val periodTitles = listOf(R.string.stats_today, R.string.stats_three_days, R.string.stats_thirty_days)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        period = (savedInstanceState?.getInt("period") ?: 0).coerceIn(0, 2)
        schema = savedInstanceState?.getString("schema")
        val toolbar = MaterialToolbar(this).apply {
            setTitle(R.string.stats_title)
            setNavigationIcon(R.drawable.ic_baseline_arrow_back_24)
        }
        content = column().apply { setPadding(dp(16), dp(12), dp(16), dp(24)) }
        setContentView(column().apply {
            addView(toolbar, LinearLayout.LayoutParams(-1, -2))
            addView(ScrollView(this@InputStatsActivity).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        setSupportActionBar(toolbar)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    }

    override fun onStart() { super.onStart(); refresh() }
    override fun onStop() { loading?.cancel(); super.onStop() }
    override fun onDestroy() { FcitxDaemon.disconnect(connectionName); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("period", period); outState.putString("schema", schema)
        super.onSaveInstanceState(outState)
    }
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, R.string.stats_refresh).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        return true
    }
    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == 1) { refresh(); return true }
        return super.onOptionsItemSelected(item)
    }

    private fun refresh() {
        loading?.cancel()
        content.removeAllViews()
        content.addView(OperationStatusView(this).apply {
            show(getString(R.string.stats_loading), state = OperationStatusView.State.WORKING)
        })
        loading = lifecycleScope.launch {
            try {
                val raw = connection.runOnReady { getAddonSubConfig("rime", "lince-statistics") }
                today = LocalDate.now()
                val parsed = withContext(Dispatchers.Default) {
                    UvvStatisticsSnapshot.parse(raw.findByName("Snapshot")?.value.orEmpty(), today)
                }
                profile = raw.findByName("Profile")?.value.orEmpty()
                if (parsed == null) showUnavailable() else render(parsed)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                content.removeAllViews()
                content.addView(OperationStatusView(this@InputStatsActivity).apply {
                    show(getString(R.string.stats_failed), error.localizedMessage.orEmpty(), OperationStatusView.State.ERROR)
                })
            }
        }
    }

    private fun showUnavailable() {
        content.removeAllViews()
        content.addView(OperationStatusView(this).apply {
            show(getString(R.string.stats_unavailable), getString(R.string.stats_unavailable_hint))
        })
    }

    private fun render(data: UvvStatisticsSnapshot) {
        if (schema !in data.schemas()) schema = null
        val from = today.minusDays(lengths[period] - 1)
        val totals = data.aggregate(from, today, schema)
        content.removeAllViews()
        section(null, column().apply {
            addView(ChipGroup(this@InputStatsActivity).apply {
                isSingleSelection = true; isSelectionRequired = true
                addView(chip(getString(R.string.stats_all_schemas), schema == null) { schema = null; render(data) })
                data.schemas().forEach { id -> addView(chip(id, schema == id) { schema = id; render(data) }) }
            })
            addView(ChipGroup(this@InputStatsActivity).apply {
                isSingleSelection = true; isSelectionRequired = true
                periodTitles.forEachIndexed { index, title ->
                    addView(chip(getString(title), index == period) { period = index; render(data) })
                }
            })
        })
        section(R.string.stats_overview, StatsMetricGrid(this, 2).apply {
            addView(metric(R.string.stats_characters, number(totals.characters)))
            addView(metric(R.string.stats_commits, number(totals.commits)))
        })
        val seconds = totals.inputMilliseconds / 1000
        section(R.string.stats_speed_section, column().apply {
            addView(StatsMetricGrid(this@InputStatsActivity, 2).apply {
                addView(metric(R.string.stats_average, totals.averageCharactersPerMinute?.let(::number) ?: "--", getString(R.string.stats_speed_unit)))
                addView(metric(R.string.stats_peak, totals.peak.takeIf { it > 0 }?.let(::number) ?: "--", getString(R.string.stats_speed_unit)))
            })
            addView(metric(R.string.stats_duration, "%02d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)))
        })
        val daily = (0 until lengths[period].toInt()).map { offset ->
            val day = from.plusDays(offset.toLong())
            day to data.aggregate(day, day, schema).characters
        }
        val maximum = daily.maxOf { it.second }.coerceAtLeast(1)
        section(R.string.stats_trend, column().apply {
            if (totals.characters == 0L) addView(body(getString(R.string.stats_empty)))
            daily.forEach { (day, count) ->
                addView(body("$day  ·  ${number(count)}"))
                addView(LinearProgressIndicator(this@InputStatsActivity).apply {
                    max = 1000; setProgressCompat((count.toDouble() / maximum * 1000).toInt(), false)
                    contentDescription = "$day: ${number(count)}"
                }, LinearLayout.LayoutParams(-1, dp(8)).apply { bottomMargin = dp(12) })
            }
        })
        content.addView(body(getString(R.string.stats_profile, profile)))
        content.addView(body(getString(R.string.stats_scope_hint)))
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun body(text: String) = StatsTypography.text(this, text, StatsTypography.Role.BODY).apply { setPadding(0, dp(8), 0, dp(8)) }
    private fun metric(label: Int, value: String, unit: String = "") = column().apply {
        setPadding(0, dp(8), 0, dp(8))
        addView(StatsTypography.value(this@InputStatsActivity, value))
        addView(StatsTypography.text(this@InputStatsActivity, getString(label) + if (unit.isEmpty()) "" else " · $unit", StatsTypography.Role.LABEL))
    }
    private fun section(title: Int?, view: View) {
        content.addView(EditorUi.card(this, column().apply {
            setPadding(dp(16), dp(16), dp(16), dp(16))
            title?.let { addView(StatsTypography.text(this@InputStatsActivity, getString(it), StatsTypography.Role.SECTION)) }
            addView(view)
        }), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }
    private fun chip(title: String, checked: Boolean, select: () -> Unit) = Chip(this).apply {
        id = View.generateViewId(); text = title; isCheckable = true; isChecked = checked
        setOnClickListener { select() }
    }
    private fun number(value: Long) = NumberFormat.getIntegerInstance().format(value)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
