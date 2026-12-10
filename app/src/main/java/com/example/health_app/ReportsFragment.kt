package com.example.health_app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.health_app.databinding.FragmentReportsBinding
import com.example.health_app.ui.Format
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.time.LocalDate

class ReportsFragment : Fragment() {

    private var _b: FragmentReportsBinding? = null
    private val b get() = _b!!
    private lateinit var vm: ReportsViewModel

    // Só usado no Android 8 e 9 (antes do MediaStore.Downloads)
    private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.export()
        else Toast.makeText(requireContext(), R.string.reports_permission_denied, Toast.LENGTH_LONG).show()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentReportsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        vm = ViewModelProvider(this)[ReportsViewModel::class.java]
        val today = LocalDate.now()
        b.period.text = getString(R.string.reports_period_value, Format.dayMonth(today.minusDays(29)), Format.dayMonth(today))

        b.generate.setOnClickListener { confirmSave() }
        b.retry.setOnClickListener { startExport() }
        b.cancel.setOnClickListener { vm.cancel() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { render(it) }
            }
        }
    }

    private fun render(s: ExportState) {
        val ctx = requireContext()
        b.generate.isEnabled = s != ExportState.Running
        b.progressCard.visibility = if (s == ExportState.Running) View.VISIBLE else View.GONE
        when (s) {
            ExportState.Idle, ExportState.Running -> b.resultCard.visibility = View.GONE
            is ExportState.Success -> {
                b.resultCard.visibility = View.VISIBLE
                b.resultIcon.setImageResource(R.drawable.ic_check_circle)
                b.resultIcon.imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.hc_primary))
                b.resultText.text = getString(R.string.reports_success, s.fileName)
                b.successActions.visibility = View.VISIBLE
                b.retry.visibility = View.GONE
                b.open.setOnClickListener { openPdf(s.uri) }
                b.share.setOnClickListener { confirmShare(s.uri) }
            }
            ExportState.Failed -> {
                b.resultCard.visibility = View.VISIBLE
                b.resultIcon.setImageResource(R.drawable.ic_error)
                b.resultIcon.imageTintList = ColorStateList.valueOf(ctx.getColor(R.color.hc_error))
                b.resultText.setText(R.string.reports_error)
                b.successActions.visibility = View.GONE
                b.retry.visibility = View.VISIBLE
            }
        }
    }

    /** H5: confirma antes de gravar dados sensíveis em uma pasta compartilhada. */
    private fun confirmSave() {
        MaterialAlertDialogBuilder(requireContext())
            .setIcon(R.drawable.ic_privacy)
            .setTitle(R.string.reports_confirm_save_title)
            .setMessage(R.string.reports_confirm_save_msg)
            .setNegativeButton(R.string.common_cancel, null)
            .setPositiveButton(R.string.reports_confirm_save_btn) { _, _ -> startExport() }
            .show()
    }

    private fun startExport() {
        val needsPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        if (needsPermission) storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) else vm.export()
    }

    private fun openPdf(uri: Uri) {
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, MIME_PDF)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(view, getString(R.string.reports_open_with)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(requireContext(), R.string.reports_no_viewer, Toast.LENGTH_LONG).show()
        }
    }

    /** H5: compartilhar dados de saúde só depois de confirmação explícita. */
    private fun confirmShare(uri: Uri) {
        MaterialAlertDialogBuilder(requireContext())
            .setIcon(R.drawable.ic_share)
            .setTitle(R.string.reports_confirm_share_title)
            .setMessage(R.string.reports_confirm_share_msg)
            .setNegativeButton(R.string.common_cancel, null)
            .setPositiveButton(R.string.reports_confirm_share_btn) { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = MIME_PDF
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri("", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(send, getString(R.string.reports_share_with)))
            }
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    private companion object {
        const val MIME_PDF = "application/pdf"
    }
}
