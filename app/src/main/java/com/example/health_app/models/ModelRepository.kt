package com.example.health_app.models

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import com.example.health_app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** Modelo instalado em models/<key>/ (manifest.json + artefato + arquivos de apoio). */
data class InstalledModel(
    val key: String,
    val dir: File,
    val manifest: ModelManifest,
    val sizeBytes: Long
) {
    val modelFile: File get() = File(dir, manifest.artifactPath)
    val summaryTemplate: String? get() = manifest.summaryTemplate?.let { File(dir, it) }?.takeIf { it.isFile }
        ?.let { f -> runCatching { f.readText() }.getOrNull() }
}

data class ImportProgress(val stage: Stage, val bytes: Long, val total: Long?) {
    enum class Stage { COPYING, VERIFYING, INSTALLING }
    val fraction: Float? get() = total?.takeIf { it > 0 }?.let { (bytes.toFloat() / it).coerceIn(0f, 1f) }
}

/**
 * Modelos de IA instalados no aparelho. Tudo fica em Android/data/<app>/files/models/:
 *
 *  models/<key>/manifest.json   descrição (ver [ModelManifest])
 *  models/<key>/model.task      artefato do MediaPipe
 *  models/.staging/<uuid>/      instalação em andamento (apagada em caso de falha)
 *
 * A instalação acontece numa pasta temporária; só depois de conferida ela é renomeada para o
 * lugar definitivo. O modelo ativo só muda por [setActive], nunca por uma importação.
 * Um .task copiado por adb direto em models/ é adotado como modelo instalado.
 */
class ModelRepository(context: Context) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("model_prefs", Context.MODE_PRIVATE)

    val root: File get() = (app.getExternalFilesDir("models") ?: File(app.filesDir, "models")).apply { mkdirs() }
    private val staging: File get() = File(root, ".staging")

    fun installed(): List<InstalledModel> {
        adoptLooseTasks()
        return root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty()
            .mapNotNull { read(it) }
            .sortedWith(compareBy({ it.manifest.name.lowercase() }, { it.manifest.version }))
    }

    fun find(key: String): InstalledModel? = File(root, key).takeIf { it.isDirectory && !key.startsWith(".") }?.let { read(it) }

    /** Modelo ativo; se a escolha salva sumiu, nenhum (o usuário escolhe de novo). */
    fun active(): InstalledModel? {
        val key = prefs.getString(KEY_ACTIVE, null)
        if (key == null) {
            // Instalações antigas tinham um único .task, usado automaticamente: mantém esse comportamento
            val list = installed()
            if (list.size == 1 && list[0].manifest.generated) { setActive(list[0].key); return list[0] }
            return null
        }
        return find(key)
    }

    fun setActive(key: String?) {
        prefs.edit().apply { if (key == null) remove(KEY_ACTIVE) else putString(KEY_ACTIVE, key) }.apply()
        _changes.value++
    }

    suspend fun delete(key: String) = withContext(Dispatchers.IO) {
        val m = find(key) ?: return@withContext
        LlmHolder.release(m.key)
        if (prefs.getString(KEY_ACTIVE, null) == key) prefs.edit().remove(KEY_ACTIVE).apply()
        m.dir.deleteRecursively()
        _changes.value++
    }

    fun freeBytes(): Long = runCatching { StatFs(root.path).availableBytes }.getOrDefault(0L)

    /**
     * Importa um pacote ZIP (Health_Gemma_Mobile.zip) ou um .task avulso escolhido pelo seletor do
     * sistema (Downloads, Google Drive, cartão...). Lê em fluxo e só mexe na pasta temporária até
     * tudo ser conferido. Cancelável: a pasta temporária é apagada.
     */
    suspend fun import(uri: Uri, onProgress: (ImportProgress) -> Unit): InstalledModel = importMutex.withLock {
        withContext(Dispatchers.IO) {
            cleanStaging()
            val job = currentCoroutineContext().job
            val (name, size) = describe(uri)
            val work = File(staging, UUID.randomUUID().toString()).apply { mkdirs() }
            try {
                if (size != null && size + PackageRules.SPACE_RESERVE > freeBytes())
                    throw ModelImportException(ModelError.NotEnoughSpace(size + PackageRules.SPACE_RESERVE, freeBytes()))
                val lower = name.lowercase()
                PackageRules.trainingWeightsKind(name)?.let { throw ModelImportException(ModelError.NeedsConversion(it)) }
                PackageRules.unsupportedModelExtension(name)?.let { throw ModelImportException(ModelError.UnsupportedRuntime(it)) }

                val manifest: ModelManifest = when {
                    lower.endsWith(".task") -> copyTask(uri, name, size, work, onProgress)
                    else -> {
                        // ZIP (ou arquivo sem extensão conhecida: o conteúdo decide)
                        val stream = app.contentResolver.openInputStream(uri) ?: throw ModelImportException(ModelError.Io("não abriu"))
                        val files = stream.use {
                            PackageExtractor(
                                freeSpace = ::freeBytes,
                                checkCancelled = { if (!job.isActive) throw CancellationException() },
                                onProgress = { onProgress(ImportProgress(ImportProgress.Stage.COPYING, it, size)) }
                            ).extract(it, work)
                        }
                        onProgress(ImportProgress(ImportProgress.Stage.VERIFYING, size ?: 0, size))
                        PackageValidator.validate(files, BuildConfig.VERSION_CODE)
                    }
                }
                ensureActiveOrThrow()
                onProgress(ImportProgress(ImportProgress.Stage.INSTALLING, size ?: 0, size))
                install(work, manifest)
            } catch (e: Throwable) {
                work.deleteRecursively()
                throw when (e) {
                    is ModelImportException, is CancellationException -> e
                    is IOException -> ModelImportException(ModelError.Io(e.message ?: "erro de leitura"), e)
                    else -> e
                }
            }
        }
    }

    private suspend fun ensureActiveOrThrow() = currentCoroutineContext().ensureActive()

    private suspend fun copyTask(uri: Uri, name: String, size: Long?, work: File, onProgress: (ImportProgress) -> Unit): ModelManifest {
        val fileName = sanitizeFileName(name).let { if (it.endsWith(".task")) it else "model.task" }
        val target = File(work, fileName)
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        val stream = app.contentResolver.openInputStream(uri) ?: throw ModelImportException(ModelError.Io("não abriu"))
        stream.use { input ->
            target.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var sinceCheck = 0L
                while (true) {
                    val r = input.read(buf)
                    if (r < 0) break
                    out.write(buf, 0, r)
                    digest.update(buf, 0, r)
                    copied += r
                    sinceCheck += r
                    if (copied > PackageRules.MAX_MODEL_BYTES) throw ModelImportException(ModelError.TooLarge)
                    if (sinceCheck >= 16L shl 20) {
                        sinceCheck = 0
                        ensureActiveOrThrow()
                        if (freeBytes() < PackageRules.SPACE_RESERVE)
                            throw ModelImportException(ModelError.NotEnoughSpace(PackageRules.SPACE_RESERVE, freeBytes()))
                        onProgress(ImportProgress(ImportProgress.Stage.COPYING, copied, size))
                    }
                }
            }
        }
        onProgress(ImportProgress(ImportProgress.Stage.VERIFYING, copied, size))
        if (size != null && size > 0 && copied != size) throw ModelImportException(ModelError.Corrupted)
        if (!TaskFormat.check(target)) throw ModelImportException(ModelError.NotAModel)
        val id = keyFor(fileName.substringBeforeLast('.'))
        val manifest = ModelManifest.forLooseTask(id, fileName, copied, digest.digest().toHex(), Instant.now().toString())
        File(work, ModelManifest.FILE_NAME).writeText(manifest.toJson())
        return manifest
    }

    /**
     * Move a pasta conferida para models/<key>. Se já existir uma instalação com a mesma chave
     * (mesmo id e versão), ela vai para uma pasta de reserva e só é apagada depois da troca;
     * se algo falhar, volta para o lugar.
     */
    private suspend fun install(work: File, manifest: ModelManifest): InstalledModel {
        val key = keyFor("${manifest.id}-${manifest.version}")
        val dest = File(root, key)
        val backup = File(staging, "$key.old")
        if (dest.exists()) {
            LlmHolder.release(key)
            backup.deleteRecursively()
            if (!dest.renameTo(backup)) throw ModelImportException(ModelError.Io("não foi possível substituir a versão anterior"))
        }
        if (!work.renameTo(dest)) {
            if (backup.exists()) backup.renameTo(dest)
            throw ModelImportException(ModelError.Io("não foi possível concluir a instalação"))
        }
        backup.deleteRecursively()
        _changes.value++
        return read(dest) ?: throw ModelImportException(ModelError.Io("instalação ilegível"))
    }

    private fun read(dir: File): InstalledModel? {
        val mf = File(dir, ModelManifest.FILE_NAME).takeIf { it.isFile } ?: return null
        val manifest = runCatching { ModelManifest.parse(mf.readText()) }.getOrNull() ?: return null
        val model = File(dir, manifest.artifactPath).takeIf { it.isFile } ?: return null
        return InstalledModel(dir.name, dir, manifest, model.length())
    }

    /** .task deixado direto em models/ (adb push): vira uma instalação com manifesto gerado. */
    private fun adoptLooseTasks() {
        root.listFiles { f -> f.isFile && f.extension == "task" }.orEmpty().forEach { f ->
            if (!TaskFormat.check(f)) return@forEach
            val key = keyFor(f.nameWithoutExtension).let { base ->
                var k = base; var i = 2
                while (File(root, k).exists()) k = "$base-${i++}"
                k
            }
            val dir = File(root, key).apply { mkdirs() }
            val fileName = sanitizeFileName(f.name).let { if (it.endsWith(".task")) it else "model.task" }
            if (!f.renameTo(File(dir, fileName))) { dir.delete(); return@forEach }
            val manifest = ModelManifest.forLooseTask(keyFor(f.nameWithoutExtension), fileName, File(dir, fileName).length(), null,
                Instant.ofEpochMilli(f.lastModified()).toString())
            File(dir, ModelManifest.FILE_NAME).writeText(manifest.toJson())
        }
    }

    private fun cleanStaging() {
        staging.listFiles().orEmpty().forEach { it.deleteRecursively() }
        staging.mkdirs()
    }

    private fun describe(uri: Uri): Pair<String, Long?> {
        var name = "modelo"
        var size: Long? = null
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1).takeIf { it > 0 }
            }
        }
        return name to size
    }

    companion object {
        private const val KEY_ACTIVE = "active_model"
        private val importMutex = Mutex()
        private val _changes = MutableStateFlow(0)
        /** Muda a cada instalação, exclusão ou troca do modelo ativo. */
        val changes: StateFlow<Int> = _changes.asStateFlow()

        fun keyFor(raw: String): String = raw.lowercase().replace(Regex("""[^a-z0-9._-]+"""), "-").trim('-', '.')
            .take(80).ifEmpty { "modelo" }

        fun sanitizeFileName(raw: String): String = raw.replace(Regex("""[^A-Za-z0-9._ -]+"""), "_").trimStart('.', ' ')
            .take(120).ifEmpty { "model.task" }
    }
}
