package com.example.health_app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class OnboardingActivity : AppCompatActivity() {

    private val requiredPermissions: Set<String> = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
    )

    private enum class State { NOT_INSTALLED, UPDATE_REQUIRED, NEEDS_PERMISSION }

    private var state = State.NEEDS_PERMISSION

    private lateinit var tvStatus: TextView
    private lateinit var btnPrimary: Button
    private lateinit var btnSettings: Button

    private val requestPermissionsLauncher =
        registerForActivityResult(
            PermissionController.createRequestPermissionResultContract()
        ) { granted ->
            if (granted.containsAll(requiredPermissions)) {
                goToMain()
            } else {
                tvStatus.text = getString(R.string.onb_btn_settings)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        tvStatus = findViewById(R.id.tvStatus)
        btnPrimary = findViewById(R.id.btnPrimary)
        btnSettings = findViewById(R.id.btnSettings)

        btnPrimary.setOnClickListener { onPrimaryClick() }
        btnSettings.setOnClickListener { openHealthConnectSettings() }
    }

    override fun onResume() {
        super.onResume()
        checkStatus()
    }

    private fun checkStatus() {
        when (HealthConnectClient.getSdkStatus(this)) {
            HealthConnectClient.SDK_UNAVAILABLE -> {
                state = State.NOT_INSTALLED
                tvStatus.text = getString(R.string.onb_status_not_installed)
                btnPrimary.text = getString(R.string.onb_btn_install)
            }

            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                state = State.UPDATE_REQUIRED
                tvStatus.text = getString(R.string.onb_status_update)
                btnPrimary.text = getString(R.string.onb_btn_update)
            }

            else -> { // SDK_AVAILABLE
                val client = HealthConnectClient.getOrCreate(this)
                lifecycleScope.launch {
                    val granted = client.permissionController.getGrantedPermissions()
                    if (granted.containsAll(requiredPermissions)) {
                        goToMain()
                    } else {
                        state = State.NEEDS_PERMISSION
                        tvStatus.text = getString(R.string.onb_status_missing)
                        btnPrimary.text = getString(R.string.onb_btn_grant)
                    }
                }
            }
        }
    }

    private fun onPrimaryClick() {
        when (state) {
            State.NOT_INSTALLED, State.UPDATE_REQUIRED -> openPlayStoreForHealthConnect()
            State.NEEDS_PERMISSION -> requestPermissionsLauncher.launch(requiredPermissions)
        }
    }
    private fun openHealthConnectSettings() {
        try {
            startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            openPlayStoreForHealthConnect()
        }
    }

    private fun openPlayStoreForHealthConnect() {
        val uri = Uri.parse("market://details?id=$HEALTH_CONNECT_PACKAGE&url=healthconnect%3A%2F%2Fonboarding")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending"))
        } catch (e: ActivityNotFoundException) {
            startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$HEALTH_CONNECT_PACKAGE")
                )
            )
        }
    }

    private fun goToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    private companion object {
        const val HEALTH_CONNECT_PACKAGE = "com.google.android.apps.healthdata"
    }
}
