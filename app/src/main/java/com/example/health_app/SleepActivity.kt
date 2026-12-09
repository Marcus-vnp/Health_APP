package com.example.health_app

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.SleepStats
import com.example.health_app.ui.formatDuration
import com.example.health_app.ui.renderLoading
import com.example.health_app.ui.renderState
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import com.example.health_app.ui.setupToolbar

class SleepActivity : AppCompatActivity() {

    private val repository by lazy { HealthRepository(this) }

    private val dateTimeFormat = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")
    private val dayFormat = DateTimeFormatter.ofPattern("dd/MM")

    private lateinit var llSessions: LinearLayout
    private lateinit var llWeekly: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sleep)

        val tvStatus = findViewById<TextView>(R.id.tvStatus)
        val content = findViewById<View>(R.id.contentLayout)
        llSessions = findViewById(R.id.llSessions)
        llWeekly = findViewById(R.id.llWeekly)

        // Ponto de substituição futura: trocar por o comentário gerado pela IA
        findViewById<TextView>(R.id.tvAiComment).setText(R.string.ai_placeholder)

        renderLoading(tvStatus, content)
        lifecycleScope.launch {
            val state = repository.loadSleep(DAYS)
            renderState(state, tvStatus, content, getString(R.string.sleep_empty)) { show(it) }
        }
    }

    private fun show(stats: SleepStats) {
        findViewById<TextView>(R.id.tvAvgTotal).text =
            getString(R.string.sleep_avg_total, formatDuration(stats.avgTotal))
        findViewById<TextView>(R.id.tvAvgEffective).text =
            stats.avgEffective?.let { getString(R.string.sleep_avg_effective, formatDuration(it)) }
                ?: getString(R.string.sleep_no_stages)
        findViewById<TextView>(R.id.tvAvgStart).text =
            getString(R.string.sleep_avg_start, stats.avgStart.format(timeFormat))
        findViewById<TextView>(R.id.tvAvgEnd).text =
            getString(R.string.sleep_avg_end, stats.avgEnd.format(timeFormat))
        findViewById<TextView>(R.id.tvVarStart).text =
            getString(R.string.sleep_var_start, stats.startVariationMinutes)
        findViewById<TextView>(R.id.tvVarEnd).text =
            getString(R.string.sleep_var_end, stats.endVariationMinutes)

        val noStages = getString(R.string.sleep_effective_unavailable)

        llSessions.removeAllViews()
        stats.sessions.asReversed().forEach { s ->
            llSessions.addView(
                row(
                    getString(
                        R.string.sleep_session_row,
                        s.start.format(dateTimeFormat),   // mostra a data de início e a de término,
                        s.end.format(dateTimeFormat),     // deixando claro quando cruza a meia-noite
                        formatDuration(s.total),
                        s.effective?.let { formatDuration(it) } ?: noStages
                    )
                )
            )
        }

        llWeekly.removeAllViews()
        stats.weekly.asReversed().forEach { w ->
            llWeekly.addView(
                row(
                    getString(
                        R.string.sleep_week_row,
                        w.weekStart.format(dayFormat),
                        w.sessions,
                        formatDuration(w.avgTotal),
                        w.avgEffective?.let { formatDuration(it) } ?: noStages
                    )
                )
            )
        }
    }

    private fun row(text: String) = TextView(this).apply {
        this.text = text
        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        val pad = (6 * resources.displayMetrics.density).toInt()
        setPadding(0, pad, 0, pad)
    }

    private companion object {
        const val DAYS = 30
    }
}
