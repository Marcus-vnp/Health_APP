package com.example.health_app

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.ui.BarChartView
import com.example.health_app.ui.renderLoading
import com.example.health_app.ui.renderState
import com.google.android.material.button.MaterialButtonToggleGroup
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import com.example.health_app.ui.setupToolbar

class StepsActivity : AppCompatActivity() {

    private val repository by lazy { HealthRepository(this) }

    private lateinit var tvStatus: TextView
    private lateinit var content: View
    private lateinit var chart: BarChartView
    private lateinit var tvAverage: TextView
    private lateinit var tvBusiest: TextView
    private lateinit var tvAiComment: TextView

    private var loadJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_steps)

        tvStatus = findViewById(R.id.tvStatus)
        content = findViewById(R.id.contentLayout)
        chart = findViewById(R.id.chart)
        tvAverage = findViewById(R.id.tvAverage)
        tvBusiest = findViewById(R.id.tvBusiest)
        tvAiComment = findViewById(R.id.tvAiComment)

        // Ponto de substituição futura: trocar por o comentário gerado pela IA
        tvAiComment.setText(R.string.ai_placeholder)

        val toggle = findViewById<MaterialButtonToggleGroup>(R.id.toggleDays)
        toggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) load(if (checkedId == R.id.btn30Days) 30 else 7)
        }
        toggle.check(R.id.btn7Days) // dispara o primeiro carregamento
    }

    private fun load(days: Int) {
        loadJob?.cancel()
        renderLoading(tvStatus, content)
        loadJob = lifecycleScope.launch {
            val state = repository.loadSteps(days)
            renderState(state, tvStatus, content, getString(R.string.steps_empty, days)) { stats ->
                val number = NumberFormat.getInstance()
                val dayFormat = DateTimeFormatter.ofPattern("dd/MM")

                chart.setData(stats.days.map { it.date.format(dayFormat) to it.steps })

                tvAverage.text = getString(
                    R.string.steps_average,
                    number.format(stats.averagePerDay.roundToInt()),
                    stats.days.count { it.steps != null },
                    stats.days.size
                )
                tvBusiest.text = getString(
                    R.string.steps_busiest,
                    stats.busiestWeekday.getDisplayName(TextStyle.FULL, Locale.getDefault()),
                    number.format(stats.busiestWeekdayAverage.roundToInt())
                )
            }
        }
    }
}
