package com.example.health_app

import android.content.ContentValues
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PdfExporter(context: Context) {

    private val appContext = context.applicationContext

    suspend fun exportTestPdf(): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = createPdf(TEST_TEXT)
            saveToDownloads(newFileName(), bytes)
        }
    }

    fun createPdf(text: String): ByteArray {
        val document = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, 1).create()
            val page = document.startPage(pageInfo)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = TEXT_SIZE
            }
            page.canvas.drawText(text, MARGIN, MARGIN + TEXT_SIZE, paint)
            document.finishPage(page)

            val out = ByteArrayOutputStream()
            document.writeTo(out)
            return out.toByteArray()
        } finally {
            document.close()
        }
    }
     private suspend fun saveToDownloads(fileName: String, bytes: ByteArray): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStore(fileName, bytes)
        } else {
            saveLegacy(fileName, bytes)
        }

    private fun saveWithMediaStore(fileName: String, bytes: ByteArray): Uri {
        val resolver = appContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MIME_PDF)
            put(MediaStore.Downloads.IS_PENDING, 1) // oculta o arquivo até terminar de gravar
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Não foi possível criar o arquivo em Downloads.")

        try {
            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("Não foi possível abrir o arquivo para escrita.")
            stream.use { it.write(bytes) }

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null) // não deixa arquivo incompleto
            throw e
        }
        return uri
    }

    @Suppress("DEPRECATION")
    private suspend fun saveLegacy(fileName: String, bytes: ByteArray): Uri {
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("Pasta Downloads indisponível.")

        val file = File(dir, fileName)
        file.writeBytes(bytes)

        // Um Uri file:// não pode ser compartilhado com outros apps (Android 7+).
        // O scanner registra o arquivo e devolve o Uri content:// equivalente.
        return suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(
                appContext, arrayOf(file.absolutePath), arrayOf(MIME_PDF)
            ) { _, uri ->
                if (uri != null) cont.resume(uri)
                else cont.resumeWithException(IOException("Arquivo salvo, mas não foi possível abri-lo."))
            }
        }
    }

    // Data e hora no nome evitam sobrescrever downloads anteriores
    private fun newFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "pdf_de_teste_$stamp.pdf"
    }

    private companion object {
        const val TEST_TEXT = "PDF DE TESTE"
        const val MIME_PDF = "application/pdf"

        // A4 em pontos (1/72 polegada)
        const val PAGE_WIDTH = 595
        const val PAGE_HEIGHT = 842
        const val MARGIN = 48f
        const val TEXT_SIZE = 24f
    }
}
