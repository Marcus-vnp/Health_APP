package com.example.health_app.insights

import android.content.Context
import com.example.health_app.models.Backend
import com.example.health_app.models.GenerationConfig
import com.example.health_app.models.InstalledModel
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.google.mediapipe.tasks.genai.llminference.PromptTemplates
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Envolve o LlmInference do MediaPipe: carrega uma vez, gera texto em streaming e permite cancelar. */
class LocalLlm private constructor(
    private val engine: LlmInference,
    val key: String,
    val maxTokens: Int,
    private val generation: GenerationConfig,
    promptFormat: String?
) : AutoCloseable {

    /**
     * Formato de conversa. Muitos arquivos .task não trazem o template embutido; sem ele o modelo
     * não sabe onde termina a resposta e gera até o limite de tokens. O formato é descoberto pelo
     * vocabulário do próprio modelo (um marcador especial vira 1 token só), não pelo nome do arquivo.
     */
    private class ChatFormat(val user: String, val userEnd: String, val model: String, val stops: List<String>)

    private val format: ChatFormat = when (promptFormat) {
        "gemma" -> GEMMA
        "chatml" -> CHATML
        else -> {
            fun isSpecial(token: String) = runCatching { engine.sizeInTokens(token) == engine.sizeInTokens("x") }.getOrDefault(false)
            if (isSpecial("<|im_start|>")) CHATML else GEMMA
        }
    }

    private val control = Executors.newSingleThreadExecutor()

    private val lock = Any()
    private var busy = false
    private var closeRequested = false

    companion object {
        /** Tokens dos marcadores de conversa que o MediaPipe acrescenta ao prompt. */
        private const val TEMPLATE_RESERVE = 16

        private val GEMMA = ChatFormat("<start_of_turn>user\n", "<end_of_turn>\n", "<start_of_turn>model\n",
            listOf("<end_of_turn>", "<start_of_turn>", "<eos>"))
        private val CHATML = ChatFormat("<|im_start|>user\n", "<|im_end|>\n", "<|im_start|>assistant\n",
            listOf("<|im_end|>", "<|im_start|>", "<|endoftext|>"))

        /**
         * Carregar leva alguns segundos e usa ~1 GB de RAM; rodar fora da thread principal.
         * Use [LlmHolder] em vez de chamar direto: ele garante uma instância só por processo.
         */
        internal suspend fun load(context: Context, model: InstalledModel): LocalLlm = withContext(Dispatchers.IO) {
            val m = model.manifest
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(model.modelFile.absolutePath)
                .setMaxTokens(m.maxTokens)               // entrada + saída (tamanho do cache KV)
                .setMaxTopK(maxOf(m.generation.topK, 1))
                // GPU varia muito entre aparelhos; CPU é o padrão e o recomendado para o Galaxy A07
                .setPreferredBackend(if (m.backend == Backend.GPU) LlmInference.Backend.GPU else LlmInference.Backend.CPU)
                .build()
            LocalLlm(LlmInference.createFromOptions(context.applicationContext, options), model.key, m.maxTokens, m.generation, m.promptFormat)
        }
    }

    /** Resultado de uma geração, com as medidas de desempenho. */
    data class Result(val text: String, val firstTokenMs: Long?, val totalMs: Long, val outputTokens: Int) {
        /** Tokens por segundo na fase de escrita (depois do primeiro pedaço). */
        val tokensPerSecond: Double? get() {
            val decodeMs = totalMs - (firstTokenMs ?: return null)
            return if (decodeMs > 0 && outputTokens > 1) (outputTokens - 1) * 1000.0 / decodeMs else null
        }
    }

    fun sizeInTokens(text: String): Int = engine.sizeInTokens(text)

    /** Tokens que sobram para o prompt, reservando a saída configurada no manifesto. */
    val promptBudget: Int get() = maxTokens - generation.maxOutputTokens - TEMPLATE_RESERVE

    /**
     * Gera a resposta. [onPartial] recebe o texto acumulado a cada pedaço (não exibir antes da
     * conferência). Temperatura baixa e semente fixa vêm do manifesto: o mesmo conjunto de fatos
     * tende a gerar o mesmo texto.
     */
    suspend fun generate(prompt: String, maxChars: Int = 1200, onPartial: (String) -> Unit = {}): Result {
        val started = System.nanoTime()
        var firstAt: Long? = null
        val session = LlmInferenceSession.createFromOptions(
            engine,
            LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTemperature(generation.temperature)
                .setTopK(generation.topK)
                .apply { generation.topP?.let { setTopP(it) } }
                .setRandomSeed(generation.randomSeed)
                .setPromptTemplates(
                    PromptTemplates.builder()
                        .setUserPrefix(format.user)
                        .setUserSuffix(format.userEnd)
                        .setModelPrefix(format.model)
                        .build()
                )
                .build()
        )
        try {
            session.addQueryChunk(prompt)
        } catch (e: Exception) {
            session.close()
            throw e
        }
        synchronized(lock) { busy = true }
        val output = suspendCancellableCoroutine { cont ->
            val text = StringBuilder()
            var finished = false
            fun finish(result: String) {
                if (finished) return
                finished = true
                if (cont.isActive) cont.resume(result)
            }
            val future = session.generateResponseAsync { partial, done ->
                synchronized(text) {
                    if (finished) return@synchronized
                    if (firstAt == null && partial.isNotEmpty()) firstAt = System.nanoTime()
                    text.append(partial)
                    // Segurança extra: corta no primeiro marcador de fim ou no tamanho máximo,
                    // mesmo que o modelo não pare sozinho
                    val stopAt = format.stops.mapNotNull { m -> text.indexOf(m).takeIf { it >= 0 } }.minOrNull()
                    val tooLong = text.length > maxChars
                    val current = if (stopAt != null) text.substring(0, stopAt) else text.toString()
                    onPartial(current)
                    if (stopAt != null || tooLong) {
                        finish(current)
                        control.execute { runCatching { session.cancelGenerateResponseAsync() } }
                    } else if (done) {
                        finish(current)
                    }
                }
            }
            // A sessão só é fechada depois que a geração termina de fato (inclusive quando cancelada),
            // para não liberar memória nativa ainda em uso.
            future.addListener({
                try {
                    future.get()
                    synchronized(text) { finish(text.toString()) } // caso o "done" não tenha chegado
                } catch (e: ExecutionException) {
                    synchronized(text) { if (!finished && cont.isActive) { finished = true; cont.resumeWithException(e.cause ?: e) } }
                } catch (_: Exception) {
                    // cancelado
                } finally {
                    session.close()
                    synchronized(lock) {
                        busy = false
                        if (closeRequested) { engine.close(); control.shutdown() }
                    }
                }
            }, Runnable::run)
            cont.invokeOnCancellation { runCatching { session.cancelGenerateResponseAsync() } }
        }
        val total = (System.nanoTime() - started) / 1_000_000
        val tokens = runCatching { if (output.isEmpty()) 0 else engine.sizeInTokens(output) }.getOrDefault(0)
        return Result(output, firstAt?.let { (it - started) / 1_000_000 }, total, tokens)
    }

    /** Se ainda estiver gerando, o motor é fechado assim que a geração parar. */
    override fun close() = synchronized(lock) {
        if (busy) closeRequested = true else { engine.close(); control.shutdown() }
    }
}
