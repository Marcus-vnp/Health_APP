package com.example.health_app

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.valueOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.reflect.KClass
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var tvSteps: TextView
    private lateinit var tvHeartRate: TextView
    private lateinit var tvSleep: TextView
    private lateinit var tvOxygen: TextView
    private lateinit var tvAiComment: TextView

    private val repository by lazy { HealthRepository(this) }

    private var changesToken: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvSteps = findViewById(R.id.tvSteps)
        tvHeartRate = findViewById(R.id.tvHeartRate)
        tvSleep = findViewById(R.id.tvSleep)
        tvOxygen = findViewById(R.id.tvOxygen)
        tvAiComment = findViewById(R.id.tvAiComment)

        // Ponto de substituição futura: trocar por o comentário geral gerado pela IA
        tvAiComment.setText(R.string.ai_placeholder)

        findViewById<Button>(R.id.btnStats).setOnClickListener {
            startActivity(Intent(this, StatsActivity::class.java))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastFullRefresh = 0L // força leitura imediata ao abrir/voltar

                while (isActive) {
                    if (!hasAccess()) {
                        goToOnboarding()
                        return@repeatOnLifecycle
                    }

                    val client = HealthConnectClient.getOrCreate(this@MainActivity)

                    // Se a checagem de mudanças falhar, assume que mudou
                    val changed = safe { hasNewChanges(client) } ?: true
                    val now = SystemClock.elapsedRealtime()
                    val fullRefreshDue = now - lastFullRefresh >= FULL_REFRESH_INTERVAL_MS

                    if (changed || fullRefreshDue) {
                        refreshData(client)
                        lastFullRefresh = now
                    }

                    delay(CHANGES_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun hasAccess(): Boolean {
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) return false
        val granted = HealthConnectClient.getOrCreate(this)
            .permissionController
            .getGrantedPermissions()
        return granted.containsAll(HealthConfig.REQUIRED_PERMISSIONS)
    }

    private fun goToOnboarding() {
        startActivity(Intent(this, OnboardingActivity::class.java))
        finish()
    }

    private suspend fun hasNewChanges(client: HealthConnectClient): Boolean {
        var token = changesToken
        if (token == null) {
            changesToken = client.getChangesToken(ChangesTokenRequest(TRACKED_TYPES))
            return true
        }

        var changed = false
        do {
            val response = client.getChanges(token!!)
            if (response.changesTokenExpired) {
                // Token vence após ~30 dias sem uso: gera outro e relê tudo.
                changesToken = client.getChangesToken(ChangesTokenRequest(TRACKED_TYPES))
                return true
            }
            if (response.changes.isNotEmpty()) changed = true
            token = response.nextChangesToken
            changesToken = token
        } while (response.hasMore)

        return changed
    }

    private suspend fun refreshData(client: HealthConnectClient) {
        val steps = safe { readStepsToday(client) }
        // Média de BPM de hoje e duração média do sono (7 dias); null = sem dados
        val avgBpm = repository.loadAverageBpmToday().valueOrNull()
        val sleep = repository.loadSleep(7).valueOrNull()?.let { it.avgEffective ?: it.avgTotal }
        val oxygen = safe { readLatestOxygen(client) }

        tvSteps.text = steps?.let { NumberFormat.getInstance().format(it) } ?: PLACEHOLDER
        tvHeartRate.text = avgBpm?.toString() ?: PLACEHOLDER
        tvSleep.text = sleep?.let { formatDuration(it) } ?: PLACEHOLDER
        tvOxygen.text = oxygen?.toString() ?: PLACEHOLDER
    }
    private suspend fun readStepsToday(client: HealthConnectClient): Long {
        val startOfDay = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant()
        val result = client.aggregate(
            AggregateRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = TimeRangeFilter.between(startOfDay, Instant.now())
            )
        )
        return result[StepsRecord.COUNT_TOTAL] ?: 0L
    }

    private suspend fun readLatestOxygen(client: HealthConnectClient): Int? {
        val response = client.readRecords(
            ReadRecordsRequest(
                recordType = OxygenSaturationRecord::class,
                timeRangeFilter = lastDays(7),
                ascendingOrder = false,
                pageSize = 1
            )
        )
        return response.records.firstOrNull()?.percentage?.value?.roundToInt()
    }

    private fun lastDays(days: Long): TimeRangeFilter {
        val now = Instant.now()
        return TimeRangeFilter.between(now.minus(days, ChronoUnit.DAYS), now)
    }

    private fun formatDuration(d: Duration): String {
        val hours = d.toHours()
        val minutes = d.toMinutes() % 60
        return "${hours}h ${minutes}min"
    }

    private inline fun <T> safe(block: () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("HealthRead", "Falha ao ler dados", e)
            null
        }

    private companion object {
        const val CHANGES_POLL_INTERVAL_MS = 3_000L    // consulta a cada 3 sec
        const val FULL_REFRESH_INTERVAL_MS = 60_000L   // consulta a cada 1 min
        const val PLACEHOLDER = "--"

        val TRACKED_TYPES: Set<KClass<out Record>> = setOf(
            StepsRecord::class,
            HeartRateRecord::class,
            SleepSessionRecord::class,
            OxygenSaturationRecord::class,
        )
    }
}