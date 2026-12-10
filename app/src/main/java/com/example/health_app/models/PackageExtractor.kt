package com.example.health_app.models

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Motivos de falha mostrados ao usuário. Nenhum deles apaga ou troca o modelo ativo. */
sealed interface ModelError {
    /** O arquivo tem pesos de treinamento (Hugging Face ou LoRA): precisam passar pelo conversor no computador/Colab. */
    data class NeedsConversion(val kind: Kind) : ModelError { enum class Kind { FULL_WEIGHTS, LORA_ADAPTER } }
    data class UnsupportedRuntime(val what: String) : ModelError
    data class UnsupportedFormat(val version: Int) : ModelError
    data class AppTooOld(val requiredVersionCode: Int) : ModelError
    data class InvalidManifest(val detail: String) : ModelError
    data class ChecksumMismatch(val file: String) : ModelError
    data class UnsafeEntry(val name: String) : ModelError
    object MissingModel : ModelError
    object NotAModel : ModelError
    object TooLarge : ModelError
    object TooManyEntries : ModelError
    object SuspiciousCompression : ModelError
    data class NotEnoughSpace(val neededBytes: Long, val availableBytes: Long) : ModelError
    object Corrupted : ModelError
    data class LoadFailed(val detail: String) : ModelError
    data class Io(val detail: String) : ModelError
}

class ModelImportException(val error: ModelError, cause: Throwable? = null) : Exception(error.toString(), cause)

/** Regras de nomes e tamanhos de um pacote de modelo. Puras: testadas na JVM. */
object PackageRules {
    const val CHECKSUMS = "checksums.sha256"

    /** Arquivos pequenos (texto) que o pacote pode trazer além do modelo. */
    val TEXT_FILES = setOf(ModelManifest.FILE_NAME, "prompt.txt", "report.json", "versions.json", CHECKSUMS, "conversion_report.json", "README.md")
    const val MAX_TEXT_BYTES = 4L shl 20          // 4 MiB por arquivo de texto
    const val MAX_MODEL_BYTES = 6L shl 30         // 6 GiB: acima disso não roda num celular de 4 GB
    const val MAX_ENTRIES = 64
    /** Razão máxima descompactado/compactado. O .task já é compactado (razão ~1); texto passa de 10 com folga. */
    const val MAX_RATIO = 50
    const val RATIO_SLACK = 8L shl 20
    /** Espaço que sempre fica livre no aparelho durante a cópia. */
    const val SPACE_RESERVE = 256L shl 20

    private val SIMPLE_NAME = Regex("""[A-Za-z0-9][A-Za-z0-9._ -]{0,127}""")

    fun isSafeFileName(name: String) = SIMPLE_NAME.matches(name) && !name.contains("..")

    /**
     * Normaliza o caminho dentro do ZIP e recusa os perigosos (Zip Slip): absolutos, com "..",
     * com letra de unidade ou caracteres de controle. Devolve os segmentos do caminho.
     */
    fun segments(rawName: String): List<String> {
        val name = rawName.replace('\\', '/')
        if (name.isEmpty() || name.startsWith("/") || name.any { it.code < 0x20 } || Regex("""^[A-Za-z]:""").containsMatchIn(name))
            throw ModelImportException(ModelError.UnsafeEntry(rawName))
        val parts = name.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || parts.any { it == ".." }) throw ModelImportException(ModelError.UnsafeEntry(rawName))
        return parts
    }

    /** Arquivos de sistema que alguns compactadores incluem; ignorados sem erro. */
    fun isJunk(parts: List<String>) = parts.first() == "__MACOSX" || parts.last() == ".DS_Store" || parts.last() == "Thumbs.db"

    /** Pesos de treinamento que o celular não converte. */
    fun trainingWeightsKind(fileName: String): ModelError.NeedsConversion.Kind? {
        val n = fileName.lowercase()
        return when {
            n.startsWith("adapter_model.") || n == "adapter_config.json" -> ModelError.NeedsConversion.Kind.LORA_ADAPTER
            n.endsWith(".safetensors") || n == "pytorch_model.bin" || n.endsWith(".safetensors.index.json") ||
                n == "config.json" || n == "generation_config.json" -> ModelError.NeedsConversion.Kind.FULL_WEIGHTS
            else -> null
        }
    }

    /** Formatos de modelo que este app (MediaPipe .task) não executa. */
    fun unsupportedModelExtension(fileName: String): String? =
        fileName.substringAfterLast('.', "").lowercase().takeIf { it in setOf("litertlm", "tflite", "gguf", "onnx", "bin", "pte") }

    /** Linhas "<sha256>  <arquivo>" (formato do sha256sum). */
    fun parseChecksums(text: String): Map<String, String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .associate { line ->
            val m = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""").find(line)
                ?: throw ModelImportException(ModelError.InvalidManifest("linha inválida em $CHECKSUMS"))
            val file = m.groupValues[2].trim().removePrefix("./")
            if (!isSafeFileName(file)) throw ModelImportException(ModelError.UnsafeEntry(file))
            file to m.groupValues[1].lowercase()
        }
}

data class ExtractedFile(val file: File, val size: Long, val sha256: String)

/**
 * Descompacta um pacote de modelo lendo o ZIP em fluxo (nada do arquivo inteiro fica na RAM).
 * Só extrai nomes conhecidos para dentro de [dest]; para no primeiro sinal de pesos de treinamento,
 * caminho perigoso, excesso de arquivos, descompactação desproporcional ou falta de espaço.
 */
class PackageExtractor(
    private val freeSpace: () -> Long,
    private val checkCancelled: () -> Unit = {},
    private val onProgress: (readBytes: Long) -> Unit = {}
) {

    fun extract(input: InputStream, dest: File): Map<String, ExtractedFile> {
        val counting = CountingStream(input)
        val out = LinkedHashMap<String, ExtractedFile>()
        var entries = 0
        var written = 0L
        var folder: String? = null
        val destPath = dest.canonicalFile.toPath()
        try {
            ZipInputStream(counting).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    checkCancelled()
                    if (++entries > PackageRules.MAX_ENTRIES) throw ModelImportException(ModelError.TooManyEntries)
                    val parts = PackageRules.segments(entry.name)
                    if (entry.isDirectory || PackageRules.isJunk(parts)) continue
                    val fileName = parts.last()
                    PackageRules.trainingWeightsKind(fileName)?.let { throw ModelImportException(ModelError.NeedsConversion(it)) }
                    // Aceita os arquivos na raiz ou dentro de uma única pasta (ZIP feito a partir da pasta)
                    if (parts.size > 2) continue
                    if (parts.size == 2) {
                        if (folder == null) folder = parts[0]
                        if (parts[0] != folder) continue
                    }
                    val isModel = fileName.endsWith(".task")
                    if (!isModel && fileName !in PackageRules.TEXT_FILES) {
                        PackageRules.unsupportedModelExtension(fileName)?.let { throw ModelImportException(ModelError.UnsupportedRuntime(it)) }
                        continue
                    }
                    if (!PackageRules.isSafeFileName(fileName)) throw ModelImportException(ModelError.UnsafeEntry(entry.name))
                    if (out.containsKey(fileName)) throw ModelImportException(ModelError.InvalidManifest("arquivo repetido: $fileName"))
                    if (isModel && out.keys.any { it.endsWith(".task") }) throw ModelImportException(ModelError.InvalidManifest("mais de um .task no pacote"))

                    val target = File(dest, fileName).canonicalFile
                    if (!target.toPath().startsWith(destPath) || target.parentFile?.canonicalFile?.toPath() != destPath)
                        throw ModelImportException(ModelError.UnsafeEntry(entry.name))
                    val limit = if (isModel) PackageRules.MAX_MODEL_BYTES else PackageRules.MAX_TEXT_BYTES
                    if (entry.size > limit) throw ModelImportException(ModelError.TooLarge)

                    val digest = MessageDigest.getInstance("SHA-256")
                    var size = 0L
                    target.outputStream().use { fos ->
                        val buf = ByteArray(1 shl 16)
                        var sinceCheck = 0L
                        while (true) {
                            val r = zip.read(buf)
                            if (r < 0) break
                            size += r
                            written += r
                            if (size > limit) throw ModelImportException(ModelError.TooLarge)
                            if (written > PackageRules.MAX_RATIO * counting.count + PackageRules.RATIO_SLACK)
                                throw ModelImportException(ModelError.SuspiciousCompression)
                            sinceCheck += r
                            if (sinceCheck >= SPACE_CHECK_EVERY) {
                                sinceCheck = 0
                                checkCancelled()
                                val free = freeSpace()
                                if (free < PackageRules.SPACE_RESERVE)
                                    throw ModelImportException(ModelError.NotEnoughSpace(PackageRules.SPACE_RESERVE, free))
                                onProgress(counting.count)
                            }
                            digest.update(buf, 0, r)
                            fos.write(buf, 0, r)
                        }
                    }
                    if (entry.size >= 0 && entry.size != size) throw ModelImportException(ModelError.Corrupted)
                    out[fileName] = ExtractedFile(target, size, digest.digest().toHex())
                    onProgress(counting.count)
                }
            }
        } catch (e: ZipException) {
            throw ModelImportException(ModelError.Corrupted, e)
        } catch (e: java.io.EOFException) {
            throw ModelImportException(ModelError.Corrupted, e)
        }
        if (entries == 0) throw ModelImportException(ModelError.NotAModel)
        return out
    }

    private class CountingStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    companion object {
        private const val SPACE_CHECK_EVERY = 32L shl 20
    }
}

/**
 * Confere um pacote já extraído: manifesto, compatibilidade, presença do modelo e SHA-256
 * de cada arquivo listado em checksums.sha256 (obrigatório em pacotes ZIP).
 */
object PackageValidator {
    fun validate(files: Map<String, ExtractedFile>, appVersionCode: Int): ModelManifest {
        val manifestFile = files[ModelManifest.FILE_NAME]
        if (manifestFile == null) {
            if (files.keys.none { it.endsWith(".task") }) throw ModelImportException(ModelError.NotAModel)
            throw ModelImportException(ModelError.InvalidManifest("manifest.json ausente"))
        }
        val manifest = ModelManifest.parse(manifestFile.file.readText())
        ModelCompatibility.check(manifest, appVersionCode)
        val model = files[manifest.artifactPath] ?: throw ModelImportException(ModelError.MissingModel)
        if (manifest.sha256 == null) throw ModelImportException(ModelError.InvalidManifest("artifact.sha256 ausente"))
        if (manifest.sha256 != model.sha256) throw ModelImportException(ModelError.ChecksumMismatch(manifest.artifactPath))
        if (manifest.sizeBytes != null && manifest.sizeBytes != model.size) throw ModelImportException(ModelError.Corrupted)
        if (!TaskFormat.check(model.file)) throw ModelImportException(ModelError.Corrupted)
        if (manifest.summaryTemplate != null && manifest.summaryTemplate !in files)
            throw ModelImportException(ModelError.InvalidManifest("${manifest.summaryTemplate} ausente"))

        val sums = files[PackageRules.CHECKSUMS]?.let { PackageRules.parseChecksums(it.file.readText()) }
            ?: throw ModelImportException(ModelError.InvalidManifest("${PackageRules.CHECKSUMS} ausente"))
        if (sums[manifest.artifactPath] == null || sums[ModelManifest.FILE_NAME] == null)
            throw ModelImportException(ModelError.InvalidManifest("${PackageRules.CHECKSUMS} não cobre o modelo e o manifesto"))
        sums.forEach { (name, sha) ->
            val f = files[name] ?: throw ModelImportException(ModelError.InvalidManifest("$name listado mas ausente"))
            if (f.sha256 != sha) throw ModelImportException(ModelError.ChecksumMismatch(name))
        }
        // Arquivos extraídos fora da lista de conferência não são usados
        files.keys.filter { it != PackageRules.CHECKSUMS && it !in sums }.forEach { files[it]?.file?.delete() }
        return manifest
    }
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/**
 * Reconhece um bundle .task do MediaPipe LLM Inference sem carregá-lo: é um ZIP (com alguns bytes
 * de alinhamento antes do primeiro cabeçalho) cujo diretório central, no fim do arquivo, lista o
 * grafo TF Lite (TF_LITE_PREFILL_DECODE) e o tokenizer (TOKENIZER_MODEL).
 */
object TaskFormat {
    const val HEAD_BYTES = 1024
    const val TAIL_BYTES = 64 * 1024

    fun isMediaPipeTask(head: ByteArray, tail: ByteArray): Boolean {
        val h = String(head, Charsets.ISO_8859_1)
        val t = String(tail, Charsets.ISO_8859_1)
        return h.contains("PK\u0003\u0004") && t.contains("PK\u0005\u0006") &&
            t.contains("TF_LITE_PREFILL_DECODE") && t.contains("TOKENIZER_MODEL")
    }

    fun check(file: File): Boolean = runCatching {
        java.io.RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            val head = ByteArray(minOf(HEAD_BYTES.toLong(), len).toInt()).also { raf.readFully(it) }
            val tailLen = minOf(TAIL_BYTES.toLong(), len).toInt()
            raf.seek(len - tailLen)
            val tail = ByteArray(tailLen).also { raf.readFully(it) }
            isMediaPipeTask(head, tail)
        }
    }.getOrDefault(false)
}
