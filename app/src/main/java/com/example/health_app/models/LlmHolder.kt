package com.example.health_app.models

import android.content.Context
import android.os.Debug
import android.util.Log
import com.example.health_app.insights.LocalLlm
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Medidas da última carga do modelo. */
data class LoadStats(val loadMs: Long, val pssBeforeKb: Long, val pssAfterKb: Long) {
    val pssDeltaMb: Long get() = (pssAfterKb - pssBeforeKb) / 1024
    val pssAfterMb: Long get() = pssAfterKb / 1024
}

/**
 * Dono do único motor de IA do processo. O modelo é carregado sob demanda (na primeira pergunta
 * ou no teste), nunca há duas instâncias ao mesmo tempo e o uso é serializado: o assistente e o
 * teste da tela de modelos esperam um pelo outro em vez de carregar duas cópias (~1 GB cada).
 */
object LlmHolder {
    private const val TAG = "LlmHolder"
    private val mutex = Mutex()
    private var current: LocalLlm? = null

    @Volatile
    var lastLoad: LoadStats? = null
        private set

    /** Executa [block] com o motor de [model], carregando-o (e liberando outro) se preciso. */
    suspend fun <T> use(context: Context, model: InstalledModel, onLoading: () -> Unit = {}, block: suspend (LocalLlm, LoadStats?) -> T): T =
        mutex.withLock {
            var loaded: LoadStats? = null
            val engine = current?.takeIf { it.key == model.key } ?: run {
                current?.close()
                current = null
                onLoading()
                val before = Debug.getPss()
                val t0 = System.nanoTime()
                // Não cancelável: se a pessoa parar no meio, o modelo termina de carregar e fica pronto
                val llm = withContext(NonCancellable) { LocalLlm.load(context, model) }
                loaded = LoadStats((System.nanoTime() - t0) / 1_000_000, before, Debug.getPss())
                lastLoad = loaded
                Log.i(TAG, "modelo ${model.key} carregado em ${loaded.loadMs} ms; PSS ${loaded.pssAfterMb} MB (+${loaded.pssDeltaMb} MB)")
                current = llm
                llm
            }
            try {
                block(engine, loaded)
            } catch (e: Throwable) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    // Motor possivelmente num estado ruim (ex.: falta de memória): descarta
                    current?.close()
                    current = null
                }
                throw e
            }
        }

    /** Libera o motor (todo, ou só se for de [key]). Espera uma geração em andamento terminar. */
    suspend fun release(key: String? = null) = mutex.withLock {
        if (key == null || current?.key == key) {
            current?.close()
            current = null
        }
    }

    /** Pouca memória com o app em segundo plano: libera sem esperar, se o motor estiver livre. */
    fun trimIfIdle() {
        if (mutex.tryLock()) {
            try {
                current?.close()
                current = null
            } finally {
                mutex.unlock()
            }
        }
    }

    val loadedKey: String? get() = current?.key
}
