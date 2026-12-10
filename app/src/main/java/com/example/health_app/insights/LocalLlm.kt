package com.example.health_app.insights

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.google.mediapipe.tasks.genai.llminference.PromptTemplates
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Onde fica o arquivo do modelo (.task do MediaPipe). Não vai dentro do APK: tem ~500 MB e
 * a licença do Gemma exige que cada pessoa aceite os termos antes de baixar.
 *
 * Pasta: Android/data/com.example.health_app/files/models/ — dá para copiar com
 * `adb push modelo.task /sdcard/Android/data/com.example.health_app/files/models/`
 * ou escolher o arquivo pela própria tela.
 */
class ModelStore(private val context: Context) {

    val dir: File get() = (context.getExternalFilesDir("models") ?: File(context.filesDir, "models")).apply { mkdirs() }

    fun current(): File? = dir.listFiles { f -> f.isFile && f.extension == "task" }?.maxByOrNull { it.lastModified() }

    /** Copia o arquivo escolhido para a pasta do app; substitui o modelo anterior. */
    suspend fun import(uri: Uri, onProgress: (Float?) -> Unit): File = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "modelo.task"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        require(name.endsWith(".task")) { "not_task" }
        val tmp = File(dir, "$name.part")
        resolver.openInputStream(uri)!!.use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var copied = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    copied += r
                    onProgress(if (size > 0) copied.toFloat() / size else null)
                }
            }
        }
        dir.listFiles { f -> f.extension == "task" }?.forEach { it.delete() }
        File(dir, name).also { tmp.renameTo(it) }
    }
}

/** Envolve o LlmInference do MediaPipe: carrega uma vez, gera texto em streaming e permite cancelar. */
class LocalLlm private constructor(private val engine: LlmInference) : AutoCloseable {

    /**
     * Formato de conversa. Muitos arquivos .task não trazem o template embutido; sem ele o modelo
     * não sabe onde termina a resposta e gera até o limite de tokens. O formato é descoberto pelo
     * vocabulário do próprio modelo (um marcador especial vira 1 token só), não pelo nome do arquivo.
     */
    private class ChatFormat(val user: String, val userEnd: String, val model: String, val stops: List<String>)

    private val format: ChatFormat = run {
        fun isSpecial(token: String) = runCatching { engine.sizeInTokens(token) == engine.sizeInTokens("x") }.getOrDefault(false)
        when {
            isSpecial("<|im_start|>") -> ChatFormat("<|im_start|>user\n", "<|im_end|>\n", "<|im_start|>assistant\n",
                listOf("<|im_end|>", "<|im_start|>", "<|endoftext|>"))
            else -> ChatFormat("<start_of_turn>user\n", "<end_of_turn>\n", "<start_of_turn>model\n",
                listOf("<end_of_turn>", "<start_of_turn>", "<eos>"))
        }
    }

    private val control = Executors.newSingleThreadExecutor()

    private val lock = Any()
    private var busy = false
    private var closeRequested = false

    companion object {
        /** Carregar leva alguns segundos e usa ~1 GB de RAM; rodar fora da thread principal. */
        suspend fun load(context: Context, model: File): LocalLlm = withContext(Dispatchers.IO) {
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(model.absolutePath)
                .setMaxTokens(1024)                       // entrada + saída
                .setPreferredBackend(LlmInference.Backend.CPU) // GPU varia muito entre aparelhos
                .build()
            LocalLlm(LlmInference.createFromOptions(context.applicationContext, options))
        }
    }

    fun sizeInTokens(text: String): Int = engine.sizeInTokens(text)

    /**
     * Gera a resposta. [onPartial] recebe o texto acumulado a cada pedaço.
     * Temperatura baixa e semente fixa: o mesmo conjunto de fatos tende a gerar o mesmo texto.
     */
    suspend fun generate(prompt: String, maxChars: Int = 1200, onPartial: (String) -> Unit): String {
        val session = LlmInferenceSession.createFromOptions(
            engine,
            LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTemperature(0.2f)
                .setTopK(20)
                .setRandomSeed(7)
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
        return suspendCancellableCoroutine { cont ->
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
    }

    /** Se ainda estiver gerando, o motor é fechado assim que a geração parar. */
    override fun close() = synchronized(lock) {
        if (busy) closeRequested = true else { engine.close(); control.shutdown() }
    }
}
