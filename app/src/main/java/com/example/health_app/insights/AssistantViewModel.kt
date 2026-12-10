package com.example.health_app.insights

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.LoadState
import com.example.health_app.data.StatsCalculator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

sealed interface ModelState {
    object Missing : ModelState
    data class Importing(val progress: Float?) : ModelState
    data class Ready(val file: File) : ModelState
    object ImportFailed : ModelState
}

enum class Role { USER, ASSISTANT }

sealed interface MessageStatus {
    object Static : MessageStatus                 // texto fixo do app (boas-vindas, recusa)
    object LoadingModel : MessageStatus
    object Writing : MessageStatus
    object Checked : MessageStatus                // passou na conferência
    data class Rejected(val reason: String, val raw: String) : MessageStatus
    object Failed : MessageStatus
    object Cancelled : MessageStatus
}

/** [sources]: registros que o RAG entregou ao modelo para esta resposta (mostrados ao tocar no balão). */
data class ChatMessage(
    val id: Long,
    val role: Role,
    val text: String,
    val status: MessageStatus = MessageStatus.Static,
    val sources: List<String> = emptyList()
)

data class AssistantUi(
    val messages: List<ChatMessage> = emptyList(),
    val findings: List<Finding>? = null,          // resumo da semana; null = carregando
    val knowledge: List<Doc> = emptyList(),       // base do RAG: registros completos em texto
    val model: ModelState = ModelState.Missing,
    val busy: Boolean = false
)

/** Chat com o modelo local. Cada pergunta recebe só os fatos da semana; respostas passam pelo OutputGuard. */
private fun <T, R> LoadState<T>.map(f: (T) -> R?): LoadState<R> = when (this) {
    is LoadState.Data -> f(value)?.let { LoadState.Data(it) } ?: LoadState.Empty
    LoadState.Loading -> LoadState.Loading
    LoadState.Empty -> LoadState.Empty
    LoadState.NoPermission -> LoadState.NoPermission
    is LoadState.Error -> this
}

class AssistantViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = HealthRepository(app)
    private val store = ModelStore(app)
    private var llm: LocalLlm? = null
    private var llmFile: File? = null
    private var job: Job? = null
    private var nextId = 0L

    private val _ui = MutableStateFlow(AssistantUi(model = store.current()?.let { ModelState.Ready(it) } ?: ModelState.Missing))
    val ui: StateFlow<AssistantUi> = _ui.asStateFlow()

    init { loadFindings() }

    fun loadFindings() {
        viewModelScope.launch {
            val today = LocalDate.now()
            val steps = async { repo.loadSteps(30) }
            val sleep30 = async { repo.loadSleep(30) }
            val heart = async { repo.loadHeartRate() }
            val oxygen30 = async { repo.loadOxygen(30) }
            // Semana derivada dos mesmos 30 dias (uma leitura só por tipo)
            val first7 = today.minusDays(6)
            val sleep7 = sleep30.await().map { s -> StatsCalculator.sleep(s.sessions.filter { !it.end.toLocalDate().isBefore(first7) }) }
            val oxygen7 = oxygen30.await().map { o -> StatsCalculator.oxygen(o.readings.filter { !it.time.toLocalDate().isBefore(first7) }) }
            val findings = InsightRules.build(InsightInput(today, steps.await(), sleep7, heart.await(), oxygen7))
            val knowledge = KnowledgeBase.build(today, findings, steps.await(), sleep30.await(), heart.await(), oxygen30.await())
            _ui.update { it.copy(findings = findings, knowledge = knowledge) }
        }
    }

    fun refreshModel() {
        if (_ui.value.model is ModelState.Importing) return
        _ui.update { it.copy(model = store.current()?.let { f -> ModelState.Ready(f) } ?: ModelState.Missing) }
    }

    fun importModel(uri: Uri) {
        cancel()
        releaseModel()
        _ui.update { it.copy(model = ModelState.Importing(null)) }
        viewModelScope.launch {
            val result = runCatching {
                store.import(uri) { p -> _ui.update { it.copy(model = ModelState.Importing(p)) } }
            }
            _ui.update { it.copy(model = result.fold({ f -> ModelState.Ready(f) }, { ModelState.ImportFailed })) }
        }
    }

    /** [summary] = true usa o prompt de resumo da semana em vez do de pergunta. */
    fun send(question: String, summary: Boolean = false, blockedReply: String, tooLongReply: String) {
        val q = question.trim()
        if (q.isEmpty() || _ui.value.busy) return
        add(ChatMessage(nextId++, Role.USER, q))

        when (if (summary) TopicGuard.Result.Allowed else TopicGuard.check(q)) {
            TopicGuard.Result.Blocked -> { add(ChatMessage(nextId++, Role.ASSISTANT, blockedReply)); return }
            TopicGuard.Result.TooLong -> { add(ChatMessage(nextId++, Role.ASSISTANT, tooLongReply)); return }
            TopicGuard.Result.Allowed -> Unit
        }
        val findings = _ui.value.findings ?: return
        val model = (_ui.value.model as? ModelState.Ready)?.file ?: return

        val id = nextId++
        add(ChatMessage(id, Role.ASSISTANT, "", MessageStatus.LoadingModel))
        _ui.update { it.copy(busy = true) }

        job = viewModelScope.launch {
            try {
                val engine = llm?.takeIf { llmFile == model } ?: run {
                    releaseModel()
                    // Não cancelável: se a pessoa parar no meio, o modelo termina de carregar e fica pronto
                    withContext(NonCancellable) { LocalLlm.load(getApplication(), model) }
                        .also { llm = it; llmFile = model }
                        .also { ensureActive() }
                }
                edit(id) { it.copy(status = MessageStatus.Writing) }
                // Resumo: fatos da semana. Pergunta livre: RAG busca os registros relevantes na base completa
                val facts = if (summary) findings
                else Retriever.retrieve(q, _ui.value.knowledge, LocalDate.now()).map { Finding(it.metric, it.text) }
                edit(id) { it.copy(sources = facts.map { f -> f.text }) }
                val prompt = if (summary) InsightPrompt.build(facts) else ChatPrompt.build(facts, q)
                val raw = engine.generate(prompt, maxChars = OutputGuard.MAX_LENGTH + 100) { partial ->
                    edit(id) { it.copy(text = OutputGuard.clean(partial)) }
                }
                val checked = OutputGuard.check(raw, facts, extraAllowed = q)
                edit(id) {
                    when (checked) {
                        is GuardResult.Ok -> it.copy(text = checked.text, status = MessageStatus.Checked)
                        is GuardResult.Rejected -> it.copy(text = "", status = MessageStatus.Rejected(checked.reason, OutputGuard.clean(raw)))
                    }
                }
            } catch (e: CancellationException) {
                edit(id) { it.copy(status = MessageStatus.Cancelled) }
                throw e
            } catch (e: Throwable) {
                releaseModel()
                edit(id) { it.copy(text = "", status = MessageStatus.Failed) }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun clear() {
        cancel()
        _ui.update { it.copy(messages = emptyList()) }
    }

    private fun add(m: ChatMessage) = _ui.update { it.copy(messages = it.messages + m) }

    private fun edit(id: Long, f: (ChatMessage) -> ChatMessage) =
        _ui.update { ui -> ui.copy(messages = ui.messages.map { if (it.id == id) f(it) else it }) }

    private fun releaseModel() {
        llm?.close()
        llm = null
        llmFile = null
    }

    override fun onCleared() {
        cancel()
        releaseModel()
    }
}
