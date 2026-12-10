package com.example.health_app

import android.os.Bundle
import androidx.activity.viewModels
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.StepsStats
import com.example.health_app.databinding.ActivityStepsBinding
import com.example.health_app.ui.BarChartView
import com.example.health_app.ui.DetailActivity
import com.example.health_app.ui.FULL_ROW
import com.example.health_app.ui.Format
import com.example.health_app.ui.adaptColumns
import com.example.health_app.ui.addValueRow
import com.example.health_app.ui.set
import com.example.health_app.ui.setupChartListToggle

class StepsActivity : DetailActivity<StepsStats>() {

    override val vm: StepsViewModel by viewModels()
    override val permission = HealthRepository.STEPS
    private lateinit var b: ActivityStepsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityStepsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tileBusiest.root.tag = FULL_ROW // o dia mais movimentado ocupa a linha inteira
        b.tiles.adaptColumns()
        b.chart.setAccentColor(getColor(R.color.hc_activity))
        setupChartListToggle(b.toggleList, b.chart, b.list, b.selection, vm.showList) { vm.showList = it }
        setupDetail(b.toolbar, b.state, b.content, b.range, b.period)
    }

    override fun emptyMessage(days: Int) = getString(R.string.steps_empty, days)

    override fun bind(data: StepsStats) {
        val noRecord = getString(R.string.common_no_data)
        fun valueText(v: Long?) = v?.let { getString(R.string.value_steps, Format.number(it)) } ?: noRecord

        val withData = data.days.count { it.steps != null }
        val first = data.days.first().date
        val last = data.days.last().date

        // Gráfico
        b.chart.setData(data.days.map { d ->
            BarChartView.Bar(
                label = Format.dayMonth(d.date),
                value = d.steps?.toDouble(),
                description = "${Format.weekdayDayMonth(d.date)}: ${valueText(d.steps)}"
            )
        })
        b.chart.valueFormatter = { Format.number(it) }
        b.chart.contentDescription = getString(
            R.string.steps_chart_cd, Format.dayMonth(first), Format.dayMonth(last), withData, data.days.size,
            Format.number(data.days.maxOf { it.steps ?: 0L })
        )
        b.selection.setText(R.string.chart_tap_hint_bar)
        b.chart.onSelected = { i ->
            val d = data.days[i]
            b.selection.text = getString(R.string.steps_selected, Format.weekdayDayMonth(d.date), valueText(d.steps))
        }

        // Alternativa em lista (mais recente primeiro)
        b.list.removeAllViews()
        data.days.asReversed().forEach { d -> b.list.addValueRow(Format.weekdayDayMonth(d.date), valueText(d.steps)) }

        // Resumo
        b.tileAvg.set(
            getString(R.string.steps_avg_label),
            getString(R.string.value_steps, Format.number(data.averagePerDay)),
            getString(R.string.steps_avg_note, withData)
        )
        b.tileDays.set(getString(R.string.steps_days_label), getString(R.string.steps_days_value, withData, data.days.size))
        b.tileBusiest.set(
            getString(R.string.steps_busiest_label),
            getString(
                R.string.steps_busiest_value,
                Format.weekdayName(data.busiestWeekday),
                Format.number(data.busiestWeekdayAverage)
            )
        )
    }
}
