package com.example.health_app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ExportState {
    object Idle : ExportState
    object Running : ExportState
    data class Success(val uri: Uri, val fileName: String) : ExportState
    object Failed : ExportState
}

/** Reaproveita o PdfExporter existente; o estado sobrevive à rotação da tela. */
class ReportsViewModel(app: Application) : AndroidViewModel(app) {

    private val exporter = PdfExporter(app)
    private val _state = MutableStateFlow<ExportState>(ExportState.Idle)
    val state: StateFlow<ExportState> = _state.asStateFlow()
    private var job: Job? = null

    fun export() {
        if (_state.value == ExportState.Running) return
        _state.value = ExportState.Running
        job = viewModelScope.launch {
            val result = exporter.exportReport()
            val error = result.exceptionOrNull()
            if (error is CancellationException) return@launch
            _state.value = result.fold(
                onSuccess = { ExportState.Success(it, displayName(it)) },
                onFailure = { ExportState.Failed }
            )
        }
    }

    fun cancel() {
        job?.cancel()
        _state.value = ExportState.Idle
    }

    private fun displayName(uri: Uri): String = try {
        getApplication<Application>().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) {
        null
    } ?: uri.lastPathSegment.orEmpty()
}
