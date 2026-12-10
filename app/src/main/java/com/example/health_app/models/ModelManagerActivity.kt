package com.example.health_app.models

import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.health_app.R
import com.example.health_app.databinding.ActivityModelManagerBinding
import com.example.health_app.databinding.ItemModelBinding
import com.example.health_app.insights.GuardResult
import com.example.health_app.ui.BaseActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

/**
 * Ajustes › Modelos de IA. Importa pacotes (.zip) ou modelos (.task) pelo seletor do sistema
 * (Storage Access Framework: Downloads, Google Drive, cartão...), lista os instalados, permite
 * testar, escolher o ativo e excluir. Só lê o arquivo escolhido; nada é enviado.
 */
class ModelManagerActivity : BaseActivity() {

    private lateinit var b: ActivityModelManagerBinding
    private val vm: ModelManagerViewModel by viewModels()
    private val locale = Locale.forLanguageTag("pt-BR")

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.import(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityModelManagerBinding.inflate(layoutInflater)
        setContentView(b.root)
        setupToolbar(b.toolbar)

        // "*/*": o Google Drive costuma informar .task como application/octet-stream
        b.btnImport.setOnClickListener { pick.launch(arrayOf("*/*")) }
        b.btnCancel.setOnClickListener { vm.cancel() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.ui.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(this, bytes)

    private fun render(ui: ManagerUi) {
        val op = ui.operation
        b.btnImport.isEnabled = op == null
        b.progressCard.isVisible = op != null
        when (op) {
            is Operation.Importing -> {
                val p = op.progress
                b.progressText.text = when (p?.stage) {
                    ImportProgress.Stage.VERIFYING -> getString(R.string.models_verifying)
                    ImportProgress.Stage.INSTALLING -> getString(R.string.models_installing)
                    else -> p?.fraction?.let { getString(R.string.models_copying_pct, (it * 100).toInt()) }
                        ?: p?.let { getString(R.string.models_copying_bytes, size(it.bytes)) }
                        ?: getString(R.string.models_copying)
                }
                val f = p?.fraction
                if (f != null && p.stage == ImportProgress.Stage.COPYING) {
                    b.progress.isIndeterminate = false
                    b.progress.setProgressCompat((f * 100).toInt(), true)
                } else if (!b.progress.isIndeterminate) {
                    b.progress.isIndeterminate = true
                }
                b.btnCancel.isVisible = true
            }
            is Operation.Testing -> {
                b.progressText.text = getString(if (op.loading) R.string.models_test_loading else R.string.models_test_writing)
                if (!b.progress.isIndeterminate) b.progress.isIndeterminate = true
                b.btnCancel.isVisible = true
            }
            null -> Unit
        }

        b.freeSpace.text = getString(R.string.models_free_space, size(ui.freeBytes))
        b.empty.isVisible = ui.models.isEmpty()
        b.list.removeAllViews()
        ui.models.forEach { m -> bindItem(ItemModelBinding.inflate(layoutInflater, b.list, true), m, ui) }

        ui.event?.let { vm.consumeEvent(); handle(it) }
    }

    private fun bindItem(item: ItemModelBinding, m: InstalledModel, ui: ManagerUi) {
        val mf = m.manifest
        val active = m.key == ui.activeKey
        val idle = ui.operation == null
        item.name.text = mf.name
        item.version.text = listOfNotNull(
            if (mf.generated) getString(R.string.models_version_unknown) else getString(R.string.models_version, mf.version),
            if (active) getString(R.string.models_in_use) else null
        ).joinToString(" · ")
        val ctx = NumberFormat.getIntegerInstance(locale).format(mf.maxTokens)
        item.details.text = listOf(
            mf.architecture.takeIf { it != "?" } ?: getString(R.string.models_arch_unknown),
            mf.quantization.takeIf { it != "?" } ?: getString(R.string.models_quant_unknown),
            size(m.sizeBytes),
            mf.backend.key.uppercase(),
            getString(R.string.models_context, ctx)
        ).joinToString(" · ")
        item.capabilities.text = getString(
            if (Capability.CHAT in mf.capabilities) R.string.models_caps_chat else R.string.models_caps_summary
        )
        item.radio.isChecked = active
        item.radio.isEnabled = idle
        item.radio.contentDescription = getString(R.string.models_select_cd, mf.name)
        item.radio.setOnClickListener {
            item.radio.isChecked = active // a troca só vale depois de confirmada
            if (!active) confirmActivate(m)
        }
        item.root.setOnClickListener { if (!active && idle) confirmActivate(m) }
        item.btnTest.isEnabled = idle
        item.btnTest.setOnClickListener { vm.test(m) }
        item.btnDelete.isEnabled = idle
        item.btnDelete.setOnClickListener { confirmDelete(m, active) }
    }

    private fun confirmActivate(m: InstalledModel) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.models_activate_title, m.manifest.name))
            .setMessage(R.string.models_activate_msg)
            .setPositiveButton(R.string.models_activate_test) { _, _ -> vm.test(m, activateAfter = true) }
            .setNeutralButton(R.string.models_activate_now) { _, _ -> vm.activate(m) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun confirmDelete(m: InstalledModel, active: Boolean) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.models_delete_title, m.manifest.name))
            .setMessage(getString(if (active) R.string.models_delete_active_msg else R.string.models_delete_msg, size(m.sizeBytes)))
            .setPositiveButton(R.string.models_delete) { _, _ -> vm.delete(m) }
            .setNegativeButton(R.string.common_cancel, null)
            .show()
    }

    private fun handle(e: ManagerEvent) {
        when (e) {
            is ManagerEvent.Installed -> {
                val builder = MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.models_installed_title)
                    .setMessage(getString(R.string.models_installed_msg, e.model.manifest.name, size(e.model.sizeBytes)))
                    .setPositiveButton(R.string.models_activate_test) { _, _ -> vm.test(e.model, activateAfter = true) }
                    .setNegativeButton(R.string.models_later, null)
                builder.show()
            }
            is ManagerEvent.ImportFailed -> info(R.string.models_import_failed, errorText(e.error))
            ManagerEvent.ImportCancelled -> info(R.string.models_import_cancelled, getString(R.string.models_import_cancelled_msg))
            is ManagerEvent.Tested -> showReport(e)
            is ManagerEvent.TestFailed -> info(R.string.models_test_failed,
                getString(if (e.activateAfter) R.string.models_test_failed_kept else R.string.models_test_failed_msg, e.detail))
            is ManagerEvent.Activated -> info(R.string.models_activated, getString(R.string.models_activated_msg, e.model.manifest.name))
        }
    }

    private fun showReport(e: ManagerEvent.Tested) {
        val r = e.report
        val nf = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
        val lines = buildList {
            r.load?.let { add(getString(R.string.models_report_load, nf.format(it.loadMs / 1000.0), it.pssDeltaMb)) }
                ?: add(getString(R.string.models_report_already_loaded))
            r.firstTokenMs?.let { add(getString(R.string.models_report_first, nf.format(it / 1000.0))) }
            add(getString(R.string.models_report_speed, r.outputTokens, nf.format(r.totalMs / 1000.0),
                r.tokensPerSecond?.let { nf.format(it) } ?: "—"))
            add(getString(R.string.models_report_ram, r.pssMb, r.deviceAvailMb))
            add(getString(if (r.usedTemplate) R.string.models_report_prompt_model else R.string.models_report_prompt_app))
            add(when (val g = r.guard) {
                is GuardResult.Ok -> getString(R.string.models_report_guard_ok)
                is GuardResult.Rejected -> getString(R.string.models_report_guard_rejected, g.reason)
            })
            if (e.activateAfter) add(getString(R.string.models_report_activated))
            add("")
            add(getString(R.string.models_report_text))
            add(r.raw.ifBlank { "—" })
        }
        info(if (r.passed) R.string.models_report_title_ok else R.string.models_report_title_warn, lines.joinToString("\n"))
    }

    private fun errorText(e: ModelError): String = when (e) {
        is ModelError.NeedsConversion -> getString(
            if (e.kind == ModelError.NeedsConversion.Kind.LORA_ADAPTER) R.string.models_err_lora else R.string.models_err_hf)
        is ModelError.UnsupportedRuntime -> getString(R.string.models_err_runtime, e.what)
        is ModelError.UnsupportedFormat -> getString(R.string.models_err_format, e.version)
        is ModelError.AppTooOld -> getString(R.string.models_err_app_old, e.requiredVersionCode)
        is ModelError.InvalidManifest -> getString(R.string.models_err_manifest, e.detail)
        is ModelError.ChecksumMismatch -> getString(R.string.models_err_checksum, e.file)
        is ModelError.UnsafeEntry -> getString(R.string.models_err_unsafe, e.name)
        ModelError.MissingModel -> getString(R.string.models_err_missing)
        ModelError.NotAModel -> getString(R.string.models_err_not_model)
        ModelError.TooLarge -> getString(R.string.models_err_too_large)
        ModelError.TooManyEntries -> getString(R.string.models_err_entries)
        ModelError.SuspiciousCompression -> getString(R.string.models_err_bomb)
        is ModelError.NotEnoughSpace -> getString(R.string.models_err_space, size(e.neededBytes), size(e.availableBytes))
        ModelError.Corrupted -> getString(R.string.models_err_corrupted)
        is ModelError.LoadFailed -> getString(R.string.models_test_failed_msg, e.detail)
        is ModelError.Io -> getString(R.string.models_err_io, e.detail)
    }

    private fun info(title: Int, message: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.common_ok, null)
            .show()
    }
}
