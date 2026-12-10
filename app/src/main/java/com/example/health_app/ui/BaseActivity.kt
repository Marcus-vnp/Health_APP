package com.example.health_app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import com.example.health_app.FaqActivity
import com.example.health_app.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar

/**
 * Base de todas as telas: edge-to-edge, botão voltar da barra superior e
 * ações reais usadas pelos estados de erro (permissões, Play Store, FAQ).
 */
abstract class BaseActivity : AppCompatActivity() {

    private var onPermissionsResult: ((Set<String>) -> Unit)? = null
    private var hintOnMissing = true
    private var requestedPermissions: Set<String> = emptySet()

    private lateinit var permissionLauncher: ActivityResultLauncher<Set<String>>

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        permissionLauncher = registerForActivityResult(
            PermissionController.createRequestPermissionResultContract()
        ) { granted ->
            val missing = requestedPermissions - granted
            if (missing.isNotEmpty() && hintOnMissing) {
                // O Health Connect deixa de mostrar o pedido após recusas seguidas:
                // oferece o caminho manual em vez de "não acontecer nada".
                Snackbar.make(findViewById(android.R.id.content), R.string.state_no_permission_msg, Snackbar.LENGTH_LONG)
                    .setAction(R.string.common_open_settings) { openManagePermissions() }
                    .show()
            }
            onPermissionsResult?.invoke(granted)
        }
    }

    fun setupToolbar(toolbar: MaterialToolbar) {
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    }

    /** Abre o pedido oficial de permissões do Health Connect. */
    fun requestHealthPermissions(
        permissions: Set<String>,
        hintIfMissing: Boolean = true,
        onResult: (Set<String>) -> Unit = {}
    ) {
        hintOnMissing = hintIfMissing
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            openHealthConnectStore()
            return
        }
        requestedPermissions = permissions
        onPermissionsResult = onResult
        try {
            permissionLauncher.launch(permissions)
        } catch (e: ActivityNotFoundException) {
            openManagePermissions()
        }
    }

    /** Tela do sistema para liberar ou retirar as permissões deste app. */
    fun openManagePermissions() {
        val intents = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(
                    Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS")
                        .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
                )
            }
            add(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
        }
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        if (HealthConnectClient.getSdkStatus(this) != HealthConnectClient.SDK_AVAILABLE) {
            openHealthConnectStore()
        } else {
            Toast.makeText(this, R.string.settings_no_hc_settings, Toast.LENGTH_LONG).show()
        }
    }

    fun openHealthConnectStore() {
        val market = Uri.parse("market://details?id=$HC_PACKAGE&url=healthconnect%3A%2F%2Fonboarding")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, market).setPackage("com.android.vending"))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$HC_PACKAGE")))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.state_unavailable_msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openFaq(category: String? = null) {
        startActivity(Intent(this, FaqActivity::class.java).putExtra(FaqActivity.EXTRA_CATEGORY, category))
    }

    protected fun View.visible(show: Boolean) {
        visibility = if (show) View.VISIBLE else View.GONE
    }

    companion object {
        const val HC_PACKAGE = "com.google.android.apps.healthdata"
    }
}
