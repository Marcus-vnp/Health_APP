package com.example.health_app

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.ui.DotChartView
import com.example.health_app.ui.renderLoading
import com.example.health_app.ui.renderState
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.example.health_app.ui.setupToolbar

class HeartRateActivity : AppCompatActivity() {

    private val repository by lazy { HealthRepository(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_heart_rate)

        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        val content = findViewById<View>(R.id.contentLayout)
        val chart = findViewById<DotChartView>(R.id.chart)
        val tvAverage = findViewById<TextView>(R.id.tvAverage)
        val tvMin = findViewById<TextView>(R.id.tvMin)
        val tvMax = findViewById<TextView>(R.id.tvMax)
        val tvCount = findViewById<TextView>(R.id.tvCount)

        // Trocar por o comentário gerado pela IA
        findViewById<TextView>(R.id.tvAiComment).setText(R.string.ai_placeholder)

        renderLoading(tvStatus, content)
        lifecycleScope.launch {
            val state = repository.loadHeartRate()
            renderState(state, tvStatus, content, getString(R.string.hr_empty)) { stats ->
                chart.setData(stats.samples)
                tvAverage.text = getString(R.string.hr_average, stats.average.roundToInt())
                tvMin.text = getString(R.string.hr_min, stats.min)
                tvMax.text = getString(R.string.hr_max, stats.max)
                tvCount.text = getString(R.string.hr_count, stats.samples.size)
            }
        }
    }
}
