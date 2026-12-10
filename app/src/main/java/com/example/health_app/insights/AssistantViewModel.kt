package com.example.health_app.insights

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.data.LoadState
import com.example.health_app.data.StatsCalculator
import com.example.health_app.models.Capability
import com.example.health_app.models.InstalledModel
import com.example.health_app.models.LlmHolder
import com.example.health_app.models.ModelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

sealed interface ModelState {
    /** Nenhum modelo ativo; [installed] = há modelos instalados esperando ser escolhidos. */
    data class Missing(val installed: Boolean = false) : ModelState
    data class Ready(val model: InstalledModel) : ModelState
}

enum class Role { USER, ASSISTANT }

sealed interface MessageStatus {
    object Static : MessageStatus                 // texto fixo do app (boas-vindas, recusa)
    object LoadingModel : MessageStatus
    object Writing : MessageStatus
    object Checked : MessageStatus                // passou na conferência
    object FromRecords : MessageStatus            // montada pelo app a partir dos registros, sem IA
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
    val model: ModelState = ModelState.Missing(),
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
    private val models = ModelRepository(app)
    private var job: Job? = null
    private var nextId = 0L

    private val _ui = MutableStateFlow(AssistantUi())
    val ui: StateFlow<AssistantUi> = _ui.asStateFlow()

    init {
        loadFindings()
        // Instalação, exclusão ou troca na tela de modelos
        viewModelScope.launch { ModelRepository.changes.collect { refreshModel() } }
    }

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
        viewModelScope.launch {
            val state = withContext(Dispatchers.IO) {
                models.active()?.let { ModelState.Ready(it) } ?: ModelState.Missing(installed = models.installed().isNotEmpty())
            }
            _ui.update { it.copy(model = state) }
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
        val model = (_ui.value.model as? ModelState.Ready)?.model ?: return

        // Pergunta livre: o RAG busca os registros relevantes na base completa
        val records = if (summary) emptyList()
            else Retriever.retrieve(q, _ui.value.knowledge, LocalDate.now()).map { Finding(it.metric, it.text) }
        if (!summary && Capability.CHAT !in model.manifest.capabilities) {
            // Modelo especializado em resumos: os registros encontrados respondem melhor do que texto gerado
            add(ChatMessage(nextId++, Role.ASSISTANT, RecordAnswer.build(records.map { it.text }), MessageStatus.FromRecords,
                records.take(RecordAnswer.MAX_RECORDS).map { it.text }))
            return
        }

        val id = nextId++
        add(ChatMessage(id, Role.ASSISTANT, "", MessageStatus.Writing))
        _ui.update { it.copy(busy = true) }

        job = viewModelScope.launch {
            try {
                LlmHolder.use(getApplication(), model, onLoading = { edit(id) { it.copy(status = MessageStatus.LoadingModel) } }) { engine, _ ->
                    edit(id) { it.copy(status = MessageStatus.Writing) }
                    val template = if (summary) withContext(Dispatchers.IO) { model.summaryTemplate } else null
                    // Controle de contexto: tira os últimos fatos até o prompt caber no cache do modelo
                    var facts = if (summary) findings else records
                    fun prompt(f: List<Finding>) = if (summary) PromptTemplate.summary(template, f) else ChatPrompt.build(f, q)
                    while (facts.size > 1 && engine.sizeInTokens(prompt(facts)) > engine.promptBudget) facts = facts.dropLast(1)
                    edit(id) { it.copy(sources = facts.map { f -> f.text }) }
                    // O texto em produção não aparece: só a versão aprovada pelo OutputGuard é exibida
                    val result = engine.generate(prompt(facts), maxChars = OutputGuard.MAX_LENGTH + 100)
                    Log.i(TAG, "resposta: ${result.outputTokens} tokens em ${result.totalMs} ms (1º pedaço ${result.firstTokenMs} ms, " +
                        "${result.tokensPerSecond?.let { "%.1f".format(it) }} tok/s)")
                    val checked = OutputGuard.check(result.text, facts, extraAllowed = q)
                    edit(id) {
                        when (checked) {
                            is GuardResult.Ok -> it.copy(text = checked.text, status = MessageStatus.Checked)
                            is GuardResult.Rejected -> it.copy(text = "", status = MessageStatus.Rejected(checked.reason, OutputGuard.clean(result.text)))
                        }
                    }
                }
            } catch (e: CancellationException) {
                edit(id) { it.copy(status = MessageStatus.Cancelled) }
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "falha ao gerar", e)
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

    override fun onCleared() {
        cancel()
        // O motor fica no LlmHolder (carregado uma vez por processo); é liberado ao trocar de modelo
        // ou quando o sistema pede memória com o app em segundo plano.
    }

    private companion object {
        const val TAG = "Assistant"
    }
}
