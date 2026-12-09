package com.example.health_app

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import com.example.health_app.ui.setupToolbar
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import android.content.ClipData
import android.net.Uri

class StatsActivity : AppCompatActivity() {

    private lateinit var btnDownloadPdf: Button
    private val pdfExporter by lazy { PdfExporter(this) }

    // Só usado no Android 8 e 9
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) downloadPdf()
            else Toast.makeText(this, R.string.pdf_permission_denied, Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_stats)
        setupToolbar()

        open(R.id.btnSteps, StepsActivity::class.java)
        open(R.id.btnHeartRate, HeartRateActivity::class.java)
        open(R.id.btnSleep, SleepActivity::class.java)

        btnDownloadPdf = findViewById(R.id.btnDownloadPdf)
        btnDownloadPdf.setOnClickListener { onDownloadClick() }
    }

    private fun open(buttonId: Int, target: Class<*>) {
        findViewById<Button>(buttonId).setOnClickListener {
            startActivity(Intent(this, target))
        }
    }

    private fun onDownloadClick() {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
                PackageManager.PERMISSION_GRANTED

        if (needsPermission) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            downloadPdf()
        }
    }

    /** Abre o PDF mostrando a lista de apps capazes de ler PDF. */
    private fun openPdf(uri: Uri) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) // o app escolhido recebe permissão de leitura
        }
        startActivity(Intent.createChooser(viewIntent, getString(R.string.pdf_open_with)))
    }

    private fun downloadPdf() {
        btnDownloadPdf.isEnabled = false
        btnDownloadPdf.setText(R.string.pdf_generating)
        lifecycleScope.launch {
            val result = pdfExporter.exportReport()
            btnDownloadPdf.isEnabled = true
            btnDownloadPdf.setText(R.string.onb_btn_download_pdf)

            result
                .onSuccess { uri ->
                    Toast.makeText(this@StatsActivity, R.string.pdf_saved, Toast.LENGTH_LONG).show()
                    openPdf(uri)
                }
                .onFailure {
                    Toast.makeText(this@StatsActivity, R.string.pdf_error, Toast.LENGTH_LONG).show()
                }
        }
    }
}
