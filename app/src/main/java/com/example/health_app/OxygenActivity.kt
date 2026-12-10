package com.example.health_app

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.viewModels
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.OxygenStats
import com.example.health_app.databinding.ActivityOxygenBinding
import com.example.health_app.ui.DetailActivity
import com.example.health_app.ui.Format
import com.example.health_app.ui.adaptColumns
import com.example.health_app.ui.addValueRow
import com.example.health_app.ui.set

class OxygenActivity : DetailActivity<OxygenStats>() {

    override val vm: OxygenViewModel by viewModels()
    override val permission = HealthRepository.OXYGEN
    private lateinit var b: ActivityOxygenBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityOxygenBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.tiles.adaptColumns()
        setupDetail(b.toolbar, b.state, b.content, b.range, b.period)
    }

    override fun emptyMessage(days: Int) = getString(R.string.oxygen_empty, days)

    private fun pct(v: Number) = getString(R.string.value_percent, Format.number(v.toDouble()))

    override fun bind(data: OxygenStats) {
        b.tileLatest.set(getString(R.string.oxygen_latest_label), pct(data.latest.percentage), Format.dateTime(data.latest.time))
        b.tileAvg.set(getString(R.string.oxygen_avg_label), pct(data.average))
        b.tileMin.set(getString(R.string.oxygen_min_label), pct(data.min))
        b.tileCount.set(getString(R.string.oxygen_count_label), Format.number(data.readings.size))

        b.history.removeAllViews()
        val labels = HashMap<String, String>()
        data.readings.take(MAX_ROWS).forEach { r ->
            val source = r.source?.let { pkg -> labels.getOrPut(pkg) { appLabel(pkg) } }
            b.history.addValueRow(
                Format.dateTime(r.time),
                pct(r.percentage),
                source?.let { getString(R.string.common_source, it) }
            )
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    private companion object {
        const val MAX_ROWS = 200
    }
}
