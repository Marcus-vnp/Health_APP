package com.example.health_app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.activity.viewModels
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.SleepStats
import com.example.health_app.databinding.ActivitySleepBinding
import com.example.health_app.databinding.ItemSleepSessionBinding
import com.example.health_app.ui.BarChartView
import com.example.health_app.ui.DetailActivity
import com.example.health_app.ui.Format
import com.example.health_app.ui.adaptColumns
import com.example.health_app.ui.addValueRow
import com.example.health_app.ui.set
import com.example.health_app.ui.setupChartListToggle
import com.example.health_app.ui.setupExpandable
import java.time.Duration

class SleepActivity : DetailActivity<SleepStats>() {

    override val vm: SleepViewModel by viewModels()
    override val permission = HealthRepository.SLEEP
    private lateinit var b: ActivitySleepBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySleepBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tiles.adaptColumns()
        b.chart.setAccentColor(getColor(R.color.hc_sleep))
        setupChartListToggle(b.toggleList, b.chart, b.list, b.selection, vm.showList) { vm.showList = it }
        setupDetail(b.toolbar, b.state, b.content, b.range, b.period)
    }

    override fun emptyMessage(days: Int) = getString(R.string.sleep_empty, days)

    private fun dur(d: Duration) = Format.duration(this, d)

    override fun bind(data: SleepStats) {
        val noStages = getString(R.string.sleep_no_stages)

        // Resumo
        b.tileTotal.set(getString(R.string.sleep_avg_total_label), dur(data.avgTotal), spoken = Format.durationSpoken(this, data.avgTotal))
        val eff = data.avgEffective
        if (eff != null) {
            b.tileEffective.set(getString(R.string.sleep_avg_effective_label), dur(eff), spoken = Format.durationSpoken(this, eff))
        } else {
            b.tileEffective.set(
                getString(R.string.sleep_avg_effective_label),
                getString(R.string.sleep_effective_unavailable),
                getString(R.string.sleep_effective_unavailable_note)
            )
        }
        b.tileStart.set(
            getString(R.string.sleep_avg_start_label), Format.time(data.avgStart),
            getString(R.string.sleep_variation, data.startVariationMinutes)
        )
        b.tileEnd.set(
            getString(R.string.sleep_avg_end_label), Format.time(data.avgEnd),
            getString(R.string.sleep_variation, data.endVariationMinutes)
        )

        // Gráfico: duração de cada sessão (pela data em que terminou)
        val sessions = data.sessions
        b.chart.axisFormatter = { "${it.toInt()}h" }
        b.chart.valueFormatter = { dur(Duration.ofMinutes((it * 60).toLong())) }
        b.chart.setData(sessions.map { s ->
            BarChartView.Bar(
                label = Format.dayMonth(s.end.toLocalDate()),
                value = Format.hours(s.total),
                description = getString(
                    R.string.sleep_bar_cd, Format.dateTime(s.start), Format.dateTime(s.end), Format.durationSpoken(this, s.total)
                )
            )
        })
        b.chart.contentDescription = getString(
            R.string.sleep_chart_cd, sessions.size,
            Format.dayMonth(sessions.first().end.toLocalDate()), Format.dayMonth(sessions.last().end.toLocalDate())
        )
        b.selection.setText(R.string.chart_tap_hint_bar)
        b.chart.onSelected = { i ->
            val s = sessions[i]
            b.selection.text = getString(R.string.sleep_selected, Format.dateTime(s.start), Format.dateTime(s.end), dur(s.total))
        }
        b.list.removeAllViews()
        sessions.asReversed().forEach { s ->
            b.list.addValueRow(Format.weekdayDayMonth(s.end.toLocalDate()), dur(s.total))
        }

        // Média semanal: só faz sentido com pelo menos duas semanas
        val showWeekly = data.weekly.size >= 2
        b.weeklyTitle.visibility = if (showWeekly) View.VISIBLE else View.GONE
        b.weeklyCard.visibility = if (showWeekly) View.VISIBLE else View.GONE
        b.weekly.removeAllViews()
        if (showWeekly) {
            data.weekly.asReversed().forEach { w ->
                b.weekly.addValueRow(
                    getString(R.string.sleep_week_row_title, Format.dayMonth(w.weekStart)),
                    dur(w.avgTotal),
                    getString(R.string.sleep_week_row_value, w.sessions, w.avgEffective?.let { dur(it) } ?: noStages)
                )
            }
        }

        // Histórico de sessões, uma por noite, expansível
        b.sessions.removeAllViews()
        val inflater = LayoutInflater.from(this)
        sessions.asReversed().forEach { s ->
            val row = ItemSleepSessionBinding.inflate(inflater, b.sessions, true)
            row.night.text = Format.weekdayDayMonth(s.end.toLocalDate())
            val effText = s.effective?.let { dur(it) } ?: noStages
            row.summary.text = getString(R.string.sleep_session_summary, dur(s.total), effText)
            row.detailsText.text = getString(
                R.string.sleep_session_details,
                Format.dateTime(s.start), Format.dateTime(s.end), dur(s.total), effText
            )
            setupExpandable(row.header, row.details, row.chevron)
        }
    }
}
