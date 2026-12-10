package com.example.health_app

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.health.connect.client.HealthConnectClient
import com.example.health_app.databinding.ActivityOnboardingBinding
import com.example.health_app.ui.BaseActivity

/**
 * Explica, em linguagem simples, por que cada dado é lido. Permite continuar com acesso
 * parcial ou sem acesso ("Agora não"). Também é a tela de justificativa que o Health
 * Connect abre a partir das configurações de permissão.
 */
class OnboardingActivity : BaseActivity() {

    private lateinit var b: ActivityOnboardingBinding
    private val prefs by lazy { AppPreferences(this) }

    // Aberta pelo Health Connect (link "política de privacidade"/justificativa)
    private val isRationale: Boolean
        get() = intent.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" ||
            intent.action == "android.intent.action.VIEW_PERMISSION_USAGE"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityOnboardingBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.later.setOnClickListener { finishOnboarding() }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        if (isRationale) {
            b.statusCard.visibility = View.GONE
            b.later.visibility = View.GONE
            b.primary.setText(R.string.common_close)
            b.primary.setOnClickListener { finish() }
            return
        }
        when (HealthConnectClient.getSdkStatus(this)) {
            HealthConnectClient.SDK_AVAILABLE -> {
                b.statusCard.visibility = View.GONE
                b.primary.setText(R.string.onb_btn_connect)
                b.primary.setOnClickListener {
                    // Pedido pelo diálogo oficial; qualquer resultado (tudo, parte ou nada) segue para o app
                    requestHealthPermissions(HealthConfig.REQUIRED_PERMISSIONS, hintIfMissing = false) {
                        finishOnboarding()
                    }
                }
            }
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                b.statusCard.visibility = View.VISIBLE
                b.status.setText(R.string.onb_status_update)
                b.primary.setText(R.string.onb_btn_update)
                b.primary.setOnClickListener { openHealthConnectStore() }
            }
            else -> {
                b.statusCard.visibility = View.VISIBLE
                b.status.setText(R.string.onb_status_not_installed)
                b.primary.setText(R.string.onb_btn_install)
                b.primary.setOnClickListener { openHealthConnectStore() }
            }
        }
    }

    private fun finishOnboarding() {
        prefs.onboardingDone = true
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
