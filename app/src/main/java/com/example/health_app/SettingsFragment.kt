package com.example.health_app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.example.health_app.data.HealthRepository
import com.example.health_app.databinding.FragmentSettingsBinding
import com.example.health_app.models.ModelManagerActivity
import com.example.health_app.models.ModelRepository
import com.example.health_app.ui.BaseActivity
import com.example.health_app.ui.set
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ajustes: só controles que funcionam de verdade. */
class SettingsFragment : Fragment() {

    private var _b: FragmentSettingsBinding? = null
    private val b get() = _b!!
    private val prefs by lazy { AppPreferences(requireContext()) }
    private val host get() = requireActivity() as BaseActivity

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentSettingsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        bindTheme()
        b.rowA11ySystem.set(R.drawable.ic_accessibility, null, getString(R.string.settings_a11y_system),
            getString(R.string.settings_a11y_system_desc)) { openAccessibilitySettings() }
        b.rowA11yInfo.set(R.drawable.ic_info, null, getString(R.string.settings_a11y_info),
            getString(R.string.settings_a11y_info_desc)) { info(R.string.settings_a11y_info, getString(R.string.settings_a11y_info_msg)) }
        b.rowPrivacy.set(R.drawable.ic_privacy, null, getString(R.string.settings_privacy),
            getString(R.string.settings_privacy_desc)) { info(R.string.settings_privacy, getString(R.string.settings_privacy_msg)) }
        b.rowFaq.set(R.drawable.ic_help, null, getString(R.string.settings_faq),
            getString(R.string.settings_faq_desc)) { host.openFaq() }
        b.rowAbout.set(R.drawable.ic_info, null, getString(R.string.settings_about),
            getString(R.string.settings_about_desc, BuildConfig.VERSION_NAME)) {
            info(R.string.settings_about, getString(R.string.settings_about_msg, BuildConfig.VERSION_NAME))
        }
        bindPermissions()
    }

    override fun onResume() {
        super.onResume()
        bindPermissions() // o usuário pode ter mudado o acesso nas configurações do sistema
        bindModels()
    }

    private fun bindModels() {
        val binding = _b ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val active = withContext(Dispatchers.IO) { ModelRepository(requireContext()).active() }
            val sub = active?.let { getString(R.string.settings_models_desc_active, it.manifest.name) }
                ?: getString(R.string.settings_models_desc_none)
            binding.rowModels.set(R.drawable.ic_chat, null, getString(R.string.settings_models), sub) {
                startActivity(Intent(requireContext(), ModelManagerActivity::class.java))
            }
        }
    }

    private fun bindTheme() {
        b.rowTheme.set(R.drawable.ic_contrast, null, getString(R.string.settings_theme), getString(prefs.themeMode.label)) {
            val modes = ThemeMode.entries
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_theme)
                .setSingleChoiceItems(modes.map { getString(it.label) }.toTypedArray(), modes.indexOf(prefs.themeMode)) { d, i ->
                    prefs.themeMode = modes[i]
                    d.dismiss()
                    AppCompatDelegate.setDefaultNightMode(modes[i].nightMode)
                    bindTheme()
                }
                .setNegativeButton(R.string.common_cancel, null)
                .show()
        }
    }

    private fun bindPermissions() {
        val binding = _b ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val access = HealthRepository(requireContext()).loadAccess()
            val sub = if (access.available)
                getString(R.string.settings_permissions_desc, access.grantedCount, access.required.size)
            else getString(R.string.settings_permissions_unavailable)
            binding.rowPermissions.set(R.drawable.ic_lock, null, getString(R.string.settings_permissions), sub) {
                if (access.available) host.openManagePermissions() else host.openHealthConnectStore()
            }
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun info(title: Int, message: String) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.common_ok, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
