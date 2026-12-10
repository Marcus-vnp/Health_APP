package com.example.health_app.models

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** O que o modelo sabe fazer bem. Sem [CHAT], perguntas livres recebem resposta montada pelo app, sem IA. */
enum class Capability(val key: String) {
    SUMMARY("summary"),
    CHAT("chat");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

enum class Backend(val key: String) {
    CPU("cpu"),
    GPU("gpu");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key?.lowercase() } ?: CPU
    }
}

data class GenerationConfig(
    val temperature: Float = 0.2f,
    val topK: Int = 20,
    val topP: Float? = null,
    val randomSeed: Int = 7,
    val maxOutputTokens: Int = 256
)

/**
 * Descrição de um modelo instalado (manifest.json do pacote Health_Gemma_Mobile.zip).
 * O formato está documentado em tools/model_pipeline/README.md.
 */
data class ModelManifest(
    val formatVersion: Int,
    val id: String,
    val name: String,
    val version: String,
    val architecture: String,
    val baseModel: String? = null,
    val quantization: String,
    val capabilities: Set<Capability>,
    val runtime: String,
    val artifactFormat: String,
    val minRuntimeVersion: String? = null,
    val backend: Backend = Backend.CPU,
    val artifactPath: String,
    val sha256: String?,
    val sizeBytes: Long?,
    val maxTokens: Int,
    val generation: GenerationConfig = GenerationConfig(),
    /** "gemma", "chatml" ou null (o app descobre pelo vocabulário do modelo). */
    val promptFormat: String? = null,
    /** Arquivo (dentro do pacote) com o modelo de prompt de resumo; null = prompt padrão do app. */
    val summaryTemplate: String? = null,
    val minAppVersionCode: Int = 1,
    val createdAt: String? = null,
    /** Gerado pelo app ao adotar um .task avulso: sem informações confiáveis de arquitetura/quantização. */
    val generated: Boolean = false
) {
    fun toJson(): String = PRETTY.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("format_version", formatVersion)
        put("model", buildJsonObject {
            put("id", id)
            put("name", name)
            put("version", version)
            put("architecture", architecture)
            baseModel?.let { put("base_model", it) }
            put("quantization", quantization)
            put("capabilities", buildJsonArray { capabilities.forEach { add(JsonPrimitive(it.key)) } })
        })
        put("runtime", buildJsonObject {
            put("name", runtime)
            put("artifact_format", artifactFormat)
            minRuntimeVersion?.let { put("min_version", it) }
            put("backend", backend.key)
        })
        put("artifact", buildJsonObject {
            put("path", artifactPath)
            sha256?.let { put("sha256", it) }
            sizeBytes?.let { put("size_bytes", it) }
        })
        put("context", buildJsonObject { put("max_tokens", maxTokens) })
        put("generation", buildJsonObject {
            put("temperature", generation.temperature)
            put("top_k", generation.topK)
            generation.topP?.let { put("top_p", it) }
            put("random_seed", generation.randomSeed)
            put("max_output_tokens", generation.maxOutputTokens)
        })
        put("prompt", buildJsonObject {
            put("format", promptFormat?.let { JsonPrimitive(it) } ?: JsonNull)
            put("summary_template", summaryTemplate?.let { JsonPrimitive(it) } ?: JsonNull)
        })
        put("app", buildJsonObject { put("min_version_code", minAppVersionCode) })
        createdAt?.let { put("created_at", it) }
        if (generated) put("generated_by_app", true)
    })

    companion object {
        const val FORMAT_VERSION = 1
        const val RUNTIME_MEDIAPIPE = "mediapipe-llm-inference"
        const val FORMAT_TASK = "task"
        const val FILE_NAME = "manifest.json"

        /** Limite do app para o contexto (entrada + saída): acima disso a RAM de um celular de 4 GB não comporta. */
        const val MAX_CONTEXT = 4096

        private val PRETTY = Json { prettyPrint = true }
        private val ID = Regex("""[a-z0-9][a-z0-9._-]{0,63}""")
        private val SHA = Regex("""[0-9a-f]{64}""")

        /** Lê e valida a estrutura. Compatibilidade com o app/runtime fica em [ModelCompatibility]. */
        fun parse(text: String): ModelManifest {
            val root = runCatching { Json.parseToJsonElement(text) as JsonObject }
                .getOrElse { throw ModelImportException(ModelError.InvalidManifest("JSON inválido")) }
            fun bad(what: String): Nothing = throw ModelImportException(ModelError.InvalidManifest(what))

            val format = root.int("format_version") ?: bad("format_version ausente")
            if (format > FORMAT_VERSION) throw ModelImportException(ModelError.UnsupportedFormat(format))
            val model = root.obj("model") ?: bad("seção model ausente")
            val runtime = root.obj("runtime") ?: bad("seção runtime ausente")
            val artifact = root.obj("artifact") ?: bad("seção artifact ausente")
            val generation = root.obj("generation")
            val prompt = root.obj("prompt")

            val id = model.str("id") ?: bad("model.id ausente")
            if (!ID.matches(id)) bad("model.id deve ter só letras minúsculas, números, ponto, hífen ou sublinhado")
            val path = artifact.str("path") ?: bad("artifact.path ausente")
            if (!PackageRules.isSafeFileName(path)) bad("artifact.path deve ser um nome de arquivo simples")
            val sha = artifact.str("sha256")?.lowercase()
            if (sha != null && !SHA.matches(sha)) bad("artifact.sha256 inválido")
            val template = prompt?.str("summary_template")
            if (template != null && !PackageRules.isSafeFileName(template)) bad("prompt.summary_template inválido")

            val caps = (model["capabilities"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.let(Capability::of) }?.toSet()
                ?: setOf(Capability.SUMMARY, Capability.CHAT)
            val maxTokens = root.obj("context")?.int("max_tokens") ?: 1024
            if (maxTokens !in 256..MAX_CONTEXT) bad("context.max_tokens fora do intervalo 256–$MAX_CONTEXT")
            val gen = GenerationConfig(
                temperature = generation?.double("temperature")?.toFloat()?.coerceIn(0f, 2f) ?: 0.2f,
                topK = generation?.int("top_k")?.coerceIn(1, 100) ?: 20,
                topP = generation?.double("top_p")?.toFloat()?.coerceIn(0.01f, 1f),
                randomSeed = generation?.int("random_seed") ?: 7,
                maxOutputTokens = generation?.int("max_output_tokens")?.coerceIn(16, maxTokens / 2) ?: minOf(256, maxTokens / 2)
            )
            return ModelManifest(
                formatVersion = format,
                id = id,
                name = model.str("name")?.take(80) ?: id,
                version = model.str("version")?.take(40) ?: "?",
                architecture = model.str("architecture")?.take(40) ?: "?",
                baseModel = model.str("base_model")?.take(120),
                quantization = model.str("quantization")?.take(40) ?: "?",
                capabilities = caps.ifEmpty { setOf(Capability.SUMMARY) },
                runtime = runtime.str("name") ?: bad("runtime.name ausente"),
                artifactFormat = runtime.str("artifact_format") ?: path.substringAfterLast('.', ""),
                minRuntimeVersion = runtime.str("min_version"),
                backend = Backend.of(runtime.str("backend")),
                artifactPath = path,
                sha256 = sha,
                sizeBytes = artifact.long("size_bytes"),
                maxTokens = maxTokens,
                generation = gen,
                promptFormat = prompt?.str("format")?.lowercase()?.takeIf { it == "gemma" || it == "chatml" },
                summaryTemplate = template,
                minAppVersionCode = root.obj("app")?.int("min_version_code") ?: 1,
                createdAt = root.str("created_at"),
                generated = (root["generated_by_app"] as? JsonPrimitive)?.booleanOrNull == true
            )
        }

        /** Manifesto para um .task avulso (sem pacote): o app só sabe o nome e o tamanho. */
        fun forLooseTask(id: String, fileName: String, size: Long, sha256: String?, createdAt: String?) = ModelManifest(
            formatVersion = FORMAT_VERSION,
            id = id,
            name = fileName.substringBeforeLast('.'),
            version = "—",
            architecture = "?",
            quantization = "?",
            capabilities = setOf(Capability.SUMMARY, Capability.CHAT),
            runtime = RUNTIME_MEDIAPIPE,
            artifactFormat = FORMAT_TASK,
            artifactPath = fileName,
            sha256 = sha256,
            sizeBytes = size,
            maxTokens = 1024,
            createdAt = createdAt,
            generated = true
        )

        private fun JsonObject.obj(k: String) = this[k] as? JsonObject
        private fun JsonObject.prim(k: String): JsonPrimitive? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }
        private fun JsonObject.str(k: String): String? = prim(k)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
        private fun JsonObject.int(k: String): Int? = prim(k)?.intOrNull
        private fun JsonObject.long(k: String): Long? = prim(k)?.longOrNull
        private fun JsonObject.double(k: String): Double? = prim(k)?.doubleOrNull
    }
}

/** Regras de compatibilidade entre o pacote, este app e o runtime embutido. */
object ModelCompatibility {
    fun check(m: ModelManifest, appVersionCode: Int) {
        if (m.runtime != ModelManifest.RUNTIME_MEDIAPIPE || m.artifactFormat != ModelManifest.FORMAT_TASK)
            throw ModelImportException(ModelError.UnsupportedRuntime("${m.runtime} (${m.artifactFormat})"))
        if (!m.artifactPath.endsWith(".task"))
            throw ModelImportException(ModelError.UnsupportedRuntime(m.artifactPath.substringAfterLast('.')))
        if (m.minAppVersionCode > appVersionCode)
            throw ModelImportException(ModelError.AppTooOld(m.minAppVersionCode))
    }
}
