package com.example.health_app.models

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Debug
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.health_app.insights.Finding
import com.example.health_app.insights.GuardResult
import com.example.health_app.insights.Metric
import com.example.health_app.insights.OutputGuard
import com.example.health_app.insights.PromptTemplate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Resultado do teste de um modelo (com fatos fictícios, nunca com os dados da pessoa). */
data class TestReport(
    val modelKey: String,
    val load: LoadStats?,
    val firstTokenMs: Long?,
    val totalMs: Long,
    val outputTokens: Int,
    val tokensPerSecond: Double?,
    val pssMb: Long,
    val deviceAvailMb: Long,
    val usedTemplate: Boolean,
    val guard: GuardResult,
    val raw: String
) {
    val passed: Boolean get() = guard is GuardResult.Ok
}

sealed interface Operation {
    data class Importing(val progress: ImportProgress?) : Operation
    data class Testing(val key: String, val loading: Boolean) : Operation
}

sealed interface ManagerEvent {
    data class Installed(val model: InstalledModel, val firstModel: Boolean) : ManagerEvent
    data class ImportFailed(val error: ModelError) : ManagerEvent
    object ImportCancelled : ManagerEvent
    data class Tested(val model: InstalledModel, val report: TestReport, val activateAfter: Boolean) : ManagerEvent
    data class TestFailed(val model: InstalledModel, val detail: String, val activateAfter: Boolean) : ManagerEvent
    data class Activated(val model: InstalledModel) : ManagerEvent
}

data class ManagerUi(
    val models: List<InstalledModel> = emptyList(),
    val activeKey: String? = null,
    val operation: Operation? = null,
    val freeBytes: Long = 0,
    val event: ManagerEvent? = null
)

/** Fatos fictícios do teste do modelo, no mesmo formato dos calculados pelo app. */
object ModelSelfTest {
    val FACTS = listOf(
        Finding(Metric.STEPS, "Média de 8.412 passos por dia nos últimos 7 dias (7 de 7 dias com registro)."),
        Finding(Metric.STEPS, "Dia com mais passos na semana: sáb, 06/12, com 12.035 passos."),
        Finding(Metric.SLEEP, "6 noites com registro de sono nos últimos 7 dias; duração média da sessão de 7h 05min."),
        Finding(Metric.HEART_RATE, "Frequência cardíaca de hoje: média de 72 bpm, mínima de 58 bpm e máxima de 121 bpm, em 340 medições."),
        Finding(Metric.OXYGEN, "SpO₂: última medição de 97% em ter, 09/12; menor valor dos últimos 7 dias 95%, em 12 medições.")
    )
}

class ModelManagerViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = ModelRepository(app)
    private var job: Job? = null

    private val _ui = MutableStateFlow(ManagerUi())
    val ui: StateFlow<ManagerUi> = _ui.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            val (list, active) = withContext(Dispatchers.IO) { repo.installed() to repo.active()?.key }
            _ui.update { it.copy(models = list, activeKey = active, freeBytes = repo.freeBytes()) }
        }
    }

    fun consumeEvent() = _ui.update { it.copy(event = null) }

    fun import(uri: Uri) {
        if (_ui.value.operation != null) return
        _ui.update { it.copy(operation = Operation.Importing(null)) }
        job = viewModelScope.launch {
            val event = try {
                val hadModels = _ui.value.models.isNotEmpty()
                val m = repo.import(uri) { p -> _ui.update { it.copy(operation = Operation.Importing(p)) } }
                ManagerEvent.Installed(m, firstModel = !hadModels || repo.active() == null)
            } catch (e: ModelImportException) {
                ManagerEvent.ImportFailed(e.error)
            } catch (e: CancellationException) {
                _ui.update { it.copy(operation = null, event = ManagerEvent.ImportCancelled) }
                throw e
            } catch (e: OutOfMemoryError) {
                ManagerEvent.ImportFailed(ModelError.Io("memória insuficiente"))
            } catch (e: Exception) {
                ManagerEvent.ImportFailed(ModelError.Io(e.message ?: e.javaClass.simpleName))
            }
            _ui.update { it.copy(operation = null, event = event) }
            refresh()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    /**
     * Carrega o modelo e escreve um resumo com fatos fictícios; mede carga, velocidade e memória e
     * passa o texto pelo OutputGuard. Com [activateAfter], ativa o modelo se ele carregou e respondeu.
     */
    fun test(model: InstalledModel, activateAfter: Boolean = false) {
        if (_ui.value.operation != null) return
        _ui.update { it.copy(operation = Operation.Testing(model.key, loading = false)) }
        job = viewModelScope.launch {
            val event = try {
                val report = LlmHolder.use(getApplication(), model, onLoading = {
                    _ui.update { it.copy(operation = Operation.Testing(model.key, loading = true)) }
                }) { engine, load ->
                    _ui.update { it.copy(operation = Operation.Testing(model.key, loading = false)) }
                    val template = withContext(Dispatchers.IO) { model.summaryTemplate }
                    val usedTemplate = PromptTemplate.isUsable(template)
                    val prompt = PromptTemplate.summary(template, ModelSelfTest.FACTS)
                    val r = engine.generate(prompt, maxChars = OutputGuard.MAX_LENGTH + 100)
                    TestReport(
                        modelKey = model.key, load = load, firstTokenMs = r.firstTokenMs, totalMs = r.totalMs,
                        outputTokens = r.outputTokens, tokensPerSecond = r.tokensPerSecond,
                        pssMb = Debug.getPss() / 1024, deviceAvailMb = availMemMb(),
                        usedTemplate = usedTemplate,
                        guard = OutputGuard.check(r.text, ModelSelfTest.FACTS), raw = OutputGuard.clean(r.text)
                    )
                }
                if (activateAfter) activateNow(model)
                ManagerEvent.Tested(model, report, activateAfter)
            } catch (e: CancellationException) {
                _ui.update { it.copy(operation = null) }
                throw e
            } catch (e: Throwable) {
                // Falhou ao carregar ou gerar: o modelo ativo anterior continua o mesmo
                LlmHolder.release(model.key)
                ManagerEvent.TestFailed(model, e.message ?: e.javaClass.simpleName, activateAfter)
            }
            _ui.update { it.copy(operation = null, event = event) }
            refresh()
        }
    }

    /** Ativa sem testar (o teste pode levar um minuto num aparelho de entrada). */
    fun activate(model: InstalledModel) {
        viewModelScope.launch {
            activateNow(model)
            _ui.update { it.copy(event = ManagerEvent.Activated(model)) }
            refresh()
        }
    }

    private suspend fun activateNow(model: InstalledModel) {
        val previous = repo.active()?.key
        repo.setActive(model.key)
        // Libera o motor do modelo anterior; o novo carrega na próxima pergunta
        if (previous != null && previous != model.key) LlmHolder.release(previous)
    }

    fun delete(model: InstalledModel) {
        viewModelScope.launch {
            repo.delete(model.key)
            refresh()
        }
    }

    private fun availMemMb(): Long {
        val am = getApplication<Application>().getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1024 * 1024)
    }
}
