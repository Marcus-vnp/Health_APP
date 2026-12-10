package com.example.health_app

import android.os.Bundle
import androidx.activity.viewModels
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.HeartRateStats
import com.example.health_app.databinding.ActivityHeartRateBinding
import com.example.health_app.ui.DetailActivity
import com.example.health_app.ui.DotChartView
import com.example.health_app.ui.Format
import com.example.health_app.ui.adaptColumns
import com.example.health_app.ui.addValueRow
import com.example.health_app.ui.set
import com.example.health_app.ui.setupChartListToggle
import java.time.LocalDate

class HeartRateActivity : DetailActivity<HeartRateStats>() {

    override val vm: HeartRateViewModel by viewModels()
    override val permission = HealthRepository.HEART_RATE
    private lateinit var b: ActivityHeartRateBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityHeartRateBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tiles.adaptColumns()
        b.chart.setAccentColor(getColor(R.color.hc_heart))
        b.chart.unit = getString(R.string.unit_bpm)
        setupChartListToggle(b.toggleList, b.chart, b.list, b.selection, vm.showList) { vm.showList = it }
        setupDetail(b.toolbar, b.state, b.content, b.range, null)
    }

    // Período explícito: só o dia de hoje
    override fun rangeText(days: Int) = getString(R.string.hr_period, Format.longDateInline(LocalDate.now()))

    override fun emptyMessage(days: Int) = getString(R.string.hr_empty)

    override fun bind(data: HeartRateStats) {
        fun bpm(v: Number) = getString(R.string.value_bpm, Format.number(v.toDouble()))

        b.chart.setData(data.samples.map { s ->
            DotChartView.Point(
                minuteOfDay = s.time.hour * 60 + s.time.minute + s.time.second / 60f,
                value = s.bpm.toDouble(),
                description = "${Format.time(s.time)}: ${bpm(s.bpm)}"
            )
        })
        b.chart.contentDescription = getString(
            R.string.hr_chart_cd, data.samples.size, Format.number(data.min), Format.number(data.max)
        )
        b.selection.setText(R.string.hr_tap_hint)
        b.chart.onSelected = { i ->
            val s = data.samples[i]
            b.selection.text = getString(R.string.hr_selected, Format.time(s.time), Format.number(s.bpm))
        }

        // Alternativa em lista: resumo por hora (limita o tamanho mesmo com milhares de medições)
        b.list.removeAllViews()
        data.samples.groupBy { it.time.hour }.toSortedMap().forEach { (hour, list) ->
            val values = list.map { it.bpm }
            b.list.addValueRow(
                getString(R.string.hr_hour_label, hour, hour + 1),
                bpm(values.average()),
                getString(R.string.hr_hour_detail, Format.number(values.min()), Format.number(values.max()), list.size)
            )
        }

        b.tileAvg.set(getString(R.string.hr_avg_label), bpm(data.average))
        b.tileMin.set(getString(R.string.hr_min_label), bpm(data.min))
        b.tileMax.set(getString(R.string.hr_max_label), bpm(data.max))
        b.tileCount.set(getString(R.string.hr_count_label), Format.number(data.samples.size))
    }
}
