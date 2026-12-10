package com.example.health_app

import android.app.Application
import android.os.SystemClock
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.ChangesTokenRequest
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.health_app.data.AccessState
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.LoadState
import com.example.health_app.data.OxygenReading
import com.example.health_app.data.SleepStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import kotlin.reflect.KClass

data class HomeUiState(
    val access: AccessState? = null,
    val steps: LoadState<Long> = LoadState.Loading,
    val heartRate: LoadState<Long> = LoadState.Loading,
    val sleep: LoadState<SleepStats> = LoadState.Loading,
    val oxygen: LoadState<OxygenReading> = LoadState.Loading,
    val refreshing: Boolean = false,
    val lastSuccess: LocalDateTime? = null,   // última leitura concluída sem falhas
    val lastFailed: Boolean = false           // a última tentativa teve falha (dados exibidos podem ser antigos)
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = HealthRepository(app)
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var changesToken: String? = null
    private var tokenTypes: Set<KClass<out Record>> = emptySet()
    private var lastRefreshAt = 0L

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            val access = repository.loadAccess()
            val steps = async { repository.loadStepsToday() }
            val hr = async { repository.loadAverageBpmToday() }
            val sleep = async { repository.loadSleep(7) }
            val oxygen = async { repository.loadLatestOxygen() }
            val results = listOf(steps.await(), hr.await(), sleep.await(), oxygen.await())
            val failed = results.any { it is LoadState.Error }
            lastRefreshAt = SystemClock.elapsedRealtime()
            _state.update { old ->
                old.copy(
                    access = access,
                    // Falha de leitura não apaga o último dado válido (ele aparece marcado como antigo)
                    steps = keepValid(old.steps, steps.await()),
                    heartRate = keepValid(old.heartRate, hr.await()),
                    sleep = keepValid(old.sleep, sleep.await()),
                    oxygen = keepValid(old.oxygen, oxygen.await()),
                    refreshing = false,
                    lastSuccess = if (failed) old.lastSuccess else LocalDateTime.now(),
                    lastFailed = failed
                )
            }
        }
    }

    /** Releitura automática: só quando o Health Connect informa mudança ou a cada minuto. */
    suspend fun refreshIfChanged() {
        val due = SystemClock.elapsedRealtime() - lastRefreshAt >= FULL_REFRESH_INTERVAL_MS
        if (due || hasNewChanges()) refresh()
    }

    private fun <T> keepValid(old: LoadState<T>, new: LoadState<T>): LoadState<T> =
        if (new is LoadState.Error && old is LoadState.Data) old else new

    private suspend fun hasNewChanges(): Boolean {
        val access = _state.value.access ?: return false
        if (!access.available) return false
        // Só acompanha os tipos liberados: pedir token de um tipo sem permissão falha
        val types = TRACKED.filterKeys { it in access.granted }.values.toSet()
        if (types.isEmpty()) return false
        val client = HealthConnectClient.getOrCreate(getApplication())
        return try {
            var token = changesToken
            if (token == null || types != tokenTypes) {
                tokenTypes = types
                changesToken = client.getChangesToken(ChangesTokenRequest(types))
                return false
            }
            var changed = false
            do {
                val response = client.getChanges(token!!)
                if (response.changesTokenExpired) {
                    changesToken = client.getChangesToken(ChangesTokenRequest(types))
                    return true
                }
                if (response.changes.isNotEmpty()) changed = true
                token = response.nextChangesToken
                changesToken = token
            } while (response.hasMore)
            changed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Falha na checagem não força releitura a cada 3 s; a releitura por minuto cobre
            false
        }
    }

    companion object {
        const val CHANGES_POLL_INTERVAL_MS = 3_000L
        const val FULL_REFRESH_INTERVAL_MS = 60_000L

        private val TRACKED: Map<String, KClass<out Record>> = mapOf(
            HealthRepository.STEPS to StepsRecord::class,
            HealthRepository.HEART_RATE to HeartRateRecord::class,
            HealthRepository.SLEEP to SleepSessionRecord::class,
            HealthRepository.OXYGEN to OxygenSaturationRecord::class,
        )
    }
}
