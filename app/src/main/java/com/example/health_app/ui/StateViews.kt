package com.example.health_app.ui

import android.view.View
import androidx.core.view.ViewCompat
import androidx.health.connect.client.HealthConnectClient
import com.example.health_app.FaqActivity
import com.example.health_app.R
import com.example.health_app.data.LoadState
import com.example.health_app.databinding.ViewStateBinding

/**
 * EmptyState / ErrorState reutilizável. Cada estado explica o ocorrido e oferece
 * uma ação real (tentar de novo, liberar acesso, instalar o Health Connect ou ajuda).
 */
class StateController(
    private val b: ViewStateBinding,
    private val activity: BaseActivity,
    private val permission: String,
    private val onRetry: () -> Unit
) {
    fun showLoading() {
        b.root.visibility = View.VISIBLE
        b.progress.visibility = View.VISIBLE
        b.icon.visibility = View.GONE
        b.title.setText(R.string.common_loading)
        b.message.visibility = View.GONE
        b.primary.visibility = View.GONE
        b.secondary.visibility = View.GONE
        ViewCompat.setAccessibilityLiveRegion(b.title, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE)
    }

    fun hide() {
        b.root.visibility = View.GONE
    }

    /** Mostra o estado; devolve true se havia dados (o chamador então exibe o conteúdo). */
    fun <T> render(state: LoadState<T>, emptyMessage: String): Boolean {
        val available = HealthConnectClient.getSdkStatus(b.root.context) == HealthConnectClient.SDK_AVAILABLE
        if (state is LoadState.Data) {
            hide(); return true
        }
        if (state is LoadState.Loading) {
            showLoading(); return false
        }
        b.root.visibility = View.VISIBLE
        b.progress.visibility = View.GONE
        b.icon.visibility = View.VISIBLE
        b.message.visibility = View.VISIBLE
        b.secondary.visibility = View.VISIBLE
        b.primary.visibility = View.VISIBLE
        b.secondary.setOnClickListener { activity.openFaq() }

        val ctx = b.root.context
        when {
            !available -> {
                b.icon.setImageResource(R.drawable.ic_error)
                b.title.setText(R.string.state_unavailable_title)
                b.message.setText(R.string.state_unavailable_msg)
                b.primary.setText(R.string.home_btn_install)
                b.primary.setOnClickListener { activity.openHealthConnectStore() }
            }
            state is LoadState.NoPermission -> {
                b.icon.setImageResource(R.drawable.ic_lock)
                b.title.setText(R.string.state_no_permission_title)
                b.message.setText(R.string.state_no_permission_msg)
                b.primary.setText(R.string.common_manage_access)
                b.primary.setOnClickListener {
                    activity.requestHealthPermissions(setOf(permission)) { onRetry() }
                }
                b.secondary.setOnClickListener { activity.openFaq(FaqActivity.CAT_PERMISSIONS) }
            }
            state is LoadState.Empty -> {
                b.icon.setImageResource(R.drawable.ic_info)
                b.title.setText(R.string.state_empty_title)
                b.message.text = emptyMessage
                b.primary.setText(R.string.common_retry)
                b.primary.setOnClickListener { onRetry() }
            }
            else -> {
                b.icon.setImageResource(R.drawable.ic_error)
                b.title.setText(R.string.state_error_title)
                b.message.text = ctx.getString(R.string.state_error_msg)
                b.primary.setText(R.string.common_retry)
                b.primary.setOnClickListener { onRetry() }
            }
        }
        return false
    }
}
