package com.example.health_app.ui

import android.view.View
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.health_app.DetailViewModel
import com.example.health_app.R
import com.example.health_app.data.LoadState
import com.example.health_app.databinding.ViewPeriodSelectorBinding
import com.example.health_app.databinding.ViewStateBinding
import com.google.android.material.appbar.MaterialToolbar
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Base das telas de detalhe: período, estados e observação do ViewModel. */
abstract class DetailActivity<T> : BaseActivity() {

    protected abstract val vm: DetailViewModel<T>
    protected abstract val permission: String
    protected abstract fun emptyMessage(days: Int): String
    protected abstract fun bind(data: T)

    private lateinit var stateController: StateController
    private lateinit var content: View
    private var range: TextView? = null

    protected fun setupDetail(
        toolbar: MaterialToolbar,
        state: ViewStateBinding,
        content: View,
        range: TextView,
        period: ViewPeriodSelectorBinding?
    ) {
        setupToolbar(toolbar)
        this.content = content
        this.range = range
        stateController = StateController(state, this, permission) { vm.reload() }

        if (period != null) {
            period.root.check(if (vm.days == 30) period.btn30.id else period.btn7.id)
            period.root.addOnButtonCheckedListener { _, id, checked ->
                if (checked) vm.ensureLoaded(if (id == period.btn30.id) 30 else 7)
            }
        }
        vm.ensureLoaded()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { render(it) }
            }
        }
    }

    /** Texto do período exibido abaixo do seletor. Telas sem período podem sobrescrever. */
    protected open fun rangeText(days: Int): String {
        val today = LocalDate.now()
        return getString(R.string.period_range, Format.dayMonth(today.minusDays(days - 1L)), Format.dayMonth(today))
    }

    private fun render(state: LoadState<T>) {
        range?.text = rangeText(vm.days)
        if (stateController.render(state, emptyMessage(vm.days))) {
            content.visibility = View.VISIBLE
            bind((state as LoadState.Data<T>).value)
        } else {
            content.visibility = View.GONE
        }
    }

    override fun onRestart() {
        super.onRestart()
        // Voltando das configurações do Health Connect: a permissão pode ter mudado
        val s = vm.state.value
        if (s is LoadState.NoPermission || s is LoadState.Error) vm.reload()
    }
}
