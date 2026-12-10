package com.example.health_app.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModelPackageTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHex()

    /** Um .task mínimo com a mesma estrutura do bundle do MediaPipe (4 bytes de alinhamento + ZIP). */
    private fun fakeTask(payload: Int = 2048): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            for ((name, size) in listOf("TF_LITE_PREFILL_DECODE" to payload, "TOKENIZER_MODEL" to 64, "METADATA" to 16)) {
                val data = ByteArray(size) { (it * 31).toByte() }
                val e = ZipEntry(name).apply {
                    method = ZipEntry.STORED; this.size = data.size.toLong(); compressedSize = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
        }
        return ByteArray(4) + bos.toByteArray()
    }

    private fun manifest(sha: String?, size: Long?, extra: String = "", path: String = "model.task", runtime: String = "mediapipe-llm-inference",
                         minApp: Int = 1, format: Int = 1) = """
        {
          "format_version": $format,
          "model": {"id": "health-gemma", "name": "Health Gemma", "version": "2026.12.10", "architecture": "gemma3-1b",
                    "base_model": "google/gemma-3-1b-it", "quantization": "dynamic_int4_block32", "capabilities": ["summary"]},
          "runtime": {"name": "$runtime", "artifact_format": "task", "backend": "cpu"},
          "artifact": {"path": "$path" ${sha?.let { ", \"sha256\": \"$it\"" } ?: ""} ${size?.let { ", \"size_bytes\": $it" } ?: ""}},
          "context": {"max_tokens": 1280},
          "generation": {"temperature": 0.2, "top_k": 20, "random_seed": 7, "max_output_tokens": 256},
          "prompt": {"format": "gemma", "summary_template": null},
          "app": {"min_version_code": $minApp}
          $extra
        }
    """.trimIndent()

    private fun zip(entries: List<Pair<String, ByteArray>>, stored: Boolean = false): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            entries.forEach { (name, data) ->
                val e = ZipEntry(name)
                if (stored) {
                    e.method = ZipEntry.STORED; e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun validPackage(prefix: String = "", tamperModel: Boolean = false): ByteArray {
        val task = fakeTask()
        val mf = manifest(sha(task), task.size.toLong()).toByteArray()
        val sums = "${sha(task)}  model.task\n${sha(mf)}  manifest.json\n".toByteArray()
        val shipped = if (tamperModel) task.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() } else task
        return zip(listOf("${prefix}manifest.json" to mf, "${prefix}model.task" to shipped, "${prefix}checksums.sha256" to sums,
            "${prefix}report.json" to "{}".toByteArray()))
    }

    private fun extract(bytes: ByteArray, free: Long = Long.MAX_VALUE): Map<String, ExtractedFile> =
        PackageExtractor(freeSpace = { free }).extract(ByteArrayInputStream(bytes), tmp.newFolder())

    private fun expectError(block: () -> Unit): ModelError {
        try { block() } catch (e: ModelImportException) { return e.error }
        fail("esperava ModelImportException"); throw IllegalStateException()
    }

    // ---------- Manifesto ----------

    @Test fun parsesManifest() {
        val m = ModelManifest.parse(manifest("a".repeat(64), 10))
        assertEquals("health-gemma", m.id)
        assertEquals("gemma3-1b", m.architecture)
        assertEquals("dynamic_int4_block32", m.quantization)
        assertEquals(setOf(Capability.SUMMARY), m.capabilities)
        assertEquals(1280, m.maxTokens)
        assertEquals(256, m.generation.maxOutputTokens)
        assertEquals("gemma", m.promptFormat)
        assertNull(m.summaryTemplate)
    }

    @Test fun manifestRoundTrip() {
        val m = ModelManifest.parse(manifest("b".repeat(64), 99))
        assertEquals(m, ModelManifest.parse(m.toJson()))
    }

    @Test fun rejectsBadManifests() {
        assertTrue(expectError { ModelManifest.parse("{ nope") } is ModelError.InvalidManifest)
        assertTrue(expectError { ModelManifest.parse(manifest(null, null, format = 2)) } is ModelError.UnsupportedFormat)
        assertTrue(expectError { ModelManifest.parse(manifest(null, null, path = "../x.task")) } is ModelError.InvalidManifest)
        assertTrue(expectError { ModelManifest.parse(manifest("xyz", null)) } is ModelError.InvalidManifest)
    }

    @Test fun compatibilityChecksRuntimeAndAppVersion() {
        val llama = ModelManifest.parse(manifest(null, null, runtime = "llama.cpp"))
        assertTrue(expectError { ModelCompatibility.check(llama, 1) } is ModelError.UnsupportedRuntime)
        val future = ModelManifest.parse(manifest(null, null, minApp = 99))
        assertEquals(ModelError.AppTooOld(99), expectError { ModelCompatibility.check(future, 1) })
        ModelCompatibility.check(ModelManifest.parse(manifest(null, null)), 1)
    }

    // ---------- Pacote ----------

    @Test fun extractsAndValidatesPackage() {
        val files = extract(validPackage())
        val m = PackageValidator.validate(files, appVersionCode = 1)
        assertEquals("model.task", m.artifactPath)
        assertTrue(files.getValue("model.task").file.isFile)
        // report.json não está em checksums.sha256: não é mantido
        assertFalse(files.getValue("report.json").file.exists())
    }

    @Test fun acceptsPackageZippedFromItsFolder() {
        PackageValidator.validate(extract(validPackage(prefix = "Health_Gemma_Mobile/")), 1)
    }

    @Test fun detectsCorruptedModel() {
        val err = expectError { PackageValidator.validate(extract(validPackage(tamperModel = true)), 1) }
        assertEquals(ModelError.ChecksumMismatch("model.task"), err)
    }

    @Test fun requiresChecksumsFile() {
        val task = fakeTask()
        val bytes = zip(listOf("manifest.json" to manifest(sha(task), null).toByteArray(), "model.task" to task))
        assertTrue(expectError { PackageValidator.validate(extract(bytes), 1) } is ModelError.InvalidManifest)
    }

    @Test fun blocksZipSlip() {
        for (name in listOf("../evil.task", "/etc/manifest.json", "a/../../manifest.json", "C:\\x\\model.task", "ok/..\\..\\model.task")) {
            val err = expectError { extract(zip(listOf(name to ByteArray(10)))) }
            assertTrue("$name -> $err", err is ModelError.UnsafeEntry)
        }
    }

    @Test fun ignoresDeepAndUnknownFiles() {
        val files = extract(zip(listOf("x/y/z/manifest.json" to ByteArray(1), "notes.txt" to ByteArray(1), "manifest.json" to "{}".toByteArray())))
        assertEquals(setOf("manifest.json"), files.keys)
    }

    @Test fun identifiesTrainingWeights() {
        val hf = zip(listOf("Health_Gemma/prompt.txt" to ByteArray(1), "Health_Gemma/merged_hf/model.safetensors" to ByteArray(100)))
        assertEquals(ModelError.NeedsConversion(ModelError.NeedsConversion.Kind.FULL_WEIGHTS), expectError { extract(hf) })
        val lora = zip(listOf("Health_Gemma/adapter/adapter_config.json" to ByteArray(1)))
        assertEquals(ModelError.NeedsConversion(ModelError.NeedsConversion.Kind.LORA_ADAPTER), expectError { extract(lora) })
        assertEquals(ModelError.NeedsConversion.Kind.FULL_WEIGHTS, PackageRules.trainingWeightsKind("model-00001-of-00002.safetensors"))
        assertNull(PackageRules.trainingWeightsKind("model.task"))
    }

    @Test fun rejectsOtherRuntimes() {
        assertEquals(ModelError.UnsupportedRuntime("gguf"), expectError { extract(zip(listOf("model.gguf" to ByteArray(10)))) })
        assertEquals(ModelError.UnsupportedRuntime("litertlm"), expectError { extract(zip(listOf("model.litertlm" to ByteArray(10)))) })
    }

    @Test fun blocksDecompressionBomb() {
        // 300 MB de zeros cabem em ~300 KB: razão muito acima do limite
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z ->
            z.putNextEntry(ZipEntry("model.task"))
            val zeros = ByteArray(1 shl 20)
            repeat(300) { z.write(zeros) }
            z.closeEntry()
        }
        assertEquals(ModelError.SuspiciousCompression, expectError { extract(bos.toByteArray()) })
    }

    @Test fun limitsTextFiles() {
        val big = ByteArray((PackageRules.MAX_TEXT_BYTES + 1).toInt()) { 'a'.code.toByte() }
        assertEquals(ModelError.TooLarge, expectError { extract(zip(listOf("prompt.txt" to big), stored = true)) })
    }

    @Test fun rejectsTooManyEntries() {
        val many = (0..PackageRules.MAX_ENTRIES).map { "f$it.txt" to ByteArray(1) }
        assertEquals(ModelError.TooManyEntries, expectError { extract(zip(many)) })
    }

    @Test fun stopsWhenDiskIsFull() {
        val task = fakeTask(payload = 40 shl 20) // 40 MB: passa do intervalo de checagem de espaço
        val err = expectError { extract(zip(listOf("model.task" to task), stored = true), free = 10L shl 20) }
        assertTrue(err is ModelError.NotEnoughSpace)
    }

    @Test fun rejectsGarbage() {
        assertEquals(ModelError.NotAModel, expectError { extract("isto não é um zip".toByteArray()) })
        assertEquals(ModelError.NotAModel, expectError { PackageValidator.validate(extract(zip(listOf("report.json" to ByteArray(2)))), 1) })
    }

    @Test fun recognizesMediaPipeTask() {
        val f = File(tmp.root, "m.task").apply { writeBytes(fakeTask()) }
        assertTrue(TaskFormat.check(f))
        val plain = File(tmp.root, "z.zip").apply { writeBytes(zip(listOf("a" to ByteArray(3)))) }
        assertFalse(TaskFormat.check(plain))
    }

    @Test fun parsesChecksums() {
        val sums = PackageRules.parseChecksums("# comentário\n${"A".repeat(64)}  model.task\n${"b".repeat(64)} *manifest.json\n")
        assertEquals(mapOf("model.task" to "a".repeat(64), "manifest.json" to "b".repeat(64)), sums)
        assertTrue(expectError { PackageRules.parseChecksums("${"a".repeat(64)}  ../x") } is ModelError.UnsafeEntry)
    }

    @Test fun keysAreFileSystemSafe() {
        assertEquals("health-gemma-2026.12.10", ModelRepository.keyFor("health-gemma-2026.12.10"))
        assertEquals("qwen2.5-0.5b-teste", ModelRepository.keyFor("Qwen2.5 0.5B teste"))
        assertEquals("x", ModelRepository.keyFor("../x"))
    }
}
