package com.example.health_app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.HeartRateStats
import com.example.health_app.data.LoadState
import com.example.health_app.data.OxygenStats
import com.example.health_app.data.SleepStats
import com.example.health_app.data.StepsStats
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Estado das telas de detalhe. O período escolhido e a opção "ver em lista" ficam no
 * SavedStateHandle (sobrevivem à rotação e à morte do processo); os dados ficam em
 * StateFlow e só são consultados de novo quando o período muda ou o usuário pede.
 */
abstract class DetailViewModel<T>(app: Application, private val handle: SavedStateHandle) : AndroidViewModel(app) {

    protected val repository = HealthRepository(app)

    private val _state = MutableStateFlow<LoadState<T>>(LoadState.Loading)
    val state: StateFlow<LoadState<T>> = _state.asStateFlow()

    private var job: Job? = null
    private var loadedDays: Int? = null

    var days: Int
        get() = handle[KEY_DAYS] ?: 7
        private set(value) { handle[KEY_DAYS] = value }

    var showList: Boolean
        get() = handle[KEY_LIST] ?: false
        set(value) { handle[KEY_LIST] = value }

    /** Carrega uma vez (ou quando o período muda). */
    fun ensureLoaded(newDays: Int = days) {
        if (newDays == loadedDays && job != null) return
        days = newDays
        reload()
    }

    fun reload() {
        job?.cancel()
        loadedDays = days
        _state.value = LoadState.Loading
        job = viewModelScope.launch { _state.value = query(days) }
    }

    protected abstract suspend fun query(days: Int): LoadState<T>

    private companion object {
        const val KEY_DAYS = "days"
        const val KEY_LIST = "show_list"
    }
}

class StepsViewModel(app: Application, handle: SavedStateHandle) : DetailViewModel<StepsStats>(app, handle) {
    override suspend fun query(days: Int) = repository.loadSteps(days)
}

class HeartRateViewModel(app: Application, handle: SavedStateHandle) : DetailViewModel<HeartRateStats>(app, handle) {
    override suspend fun query(days: Int) = repository.loadHeartRate()
}

class SleepViewModel(app: Application, handle: SavedStateHandle) : DetailViewModel<SleepStats>(app, handle) {
    override suspend fun query(days: Int) = repository.loadSleep(days)
}

class OxygenViewModel(app: Application, handle: SavedStateHandle) : DetailViewModel<OxygenStats>(app, handle) {
    override suspend fun query(days: Int) = repository.loadOxygen(days)
}
