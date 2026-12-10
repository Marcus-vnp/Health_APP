package com.example.health_app

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.example.health_app.data.HealthReport
import com.example.health_app.data.HealthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class PdfExporter(context: Context) {

    private val appContext = context.applicationContext

    suspend fun exportReport(): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val report = HealthRepository(appContext).loadReport()
            saveToDownloads(newFileName(), createPdf(report))
        }
    }

    fun createPdf(report: HealthReport): ByteArray = ReportPdfBuilder(report).build()

    private suspend fun saveToDownloads(fileName: String, bytes: ByteArray): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveWithMediaStore(fileName, bytes)
        } else {
            saveLegacy(fileName, bytes)
        }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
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

    private fun newFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        return "relatorio_saude_$stamp.pdf"
    }

    private companion object {
        const val MIME_PDF = "application/pdf"
    }
}
