package com.example.health_app

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.health_app.data.LoadState
import com.example.health_app.databinding.FragmentHomeBinding
import com.example.health_app.databinding.ViewMetricCardBinding
import com.example.health_app.ui.BaseActivity
import com.example.health_app.ui.Format
import com.example.health_app.ui.adaptColumns
import com.example.health_app.ui.markAsButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate

class HomeFragment : Fragment(), ScrollableTab {

    private var _b: FragmentHomeBinding? = null
    private val b get() = _b!!
    private lateinit var vm: HomeViewModel

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentHomeBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        vm = ViewModelProvider(this)[HomeViewModel::class.java]
        val host = requireActivity() as BaseActivity

        b.grid.adaptColumns()
        b.refresh.setOnClickListener { vm.refresh() }

        setupCard(b.cardSteps, R.drawable.ic_steps, R.color.hc_activity, R.string.metric_steps, StepsActivity::class.java)
        setupCard(b.cardHeart, R.drawable.ic_heart, R.color.hc_heart, R.string.metric_heart_rate, HeartRateActivity::class.java)
        setupCard(b.cardSleep, R.drawable.ic_sleep, R.color.hc_sleep, R.string.metric_sleep, SleepActivity::class.java)
        setupCard(b.cardOxygen, R.drawable.ic_oxygen, R.color.hc_oxygen, R.string.metric_oxygen, OxygenActivity::class.java)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { render(it, host) }
            }
        }
        // Atualização automática só com a aba visível (RESUMED); abas ocultas ficam em STARTED
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.refresh()
                while (isActive) {
                    delay(HomeViewModel.CHANGES_POLL_INTERVAL_MS)
                    vm.refreshIfChanged()
                }
            }
        }
    }

    private fun setupCard(card: ViewMetricCardBinding, icon: Int, color: Int, label: Int, target: Class<*>) {
        card.icon.setImageResource(icon)
        card.icon.imageTintList = ColorStateList.valueOf(requireContext().getColor(color))
        card.label.setText(label)
        card.root.setOnClickListener { startActivity(Intent(requireContext(), target)) }
        card.root.markAsButton()
    }

    private fun render(s: HomeUiState, host: BaseActivity) {
        b.date.text = Format.longDate(LocalDate.now())

        // SyncStatus
        b.progress.visibility = if (s.refreshing) View.VISIBLE else View.INVISIBLE
        b.refresh.isEnabled = !s.refreshing
        b.syncText.text = when {
            s.refreshing -> getString(R.string.home_sync_running)
            s.lastFailed && s.lastSuccess != null -> getString(R.string.home_sync_failed, Format.time(s.lastSuccess))
            s.lastFailed -> getString(R.string.home_sync_failed_no_data)
            s.lastSuccess != null -> getString(R.string.home_sync_ok, Format.time(s.lastSuccess))
            else -> getString(R.string.home_sync_never)
        }
        b.syncIcon.setImageResource(if (s.lastFailed) R.drawable.ic_error else R.drawable.ic_check_circle)
        b.syncIcon.imageTintList = ColorStateList.valueOf(
            requireContext().getColor(if (s.lastFailed) R.color.hc_error else R.color.hc_on_surface_variant)
        )

        // Acesso parcial / indisponível
        val access = s.access
        when {
            access == null || access.all -> b.accessCard.visibility = View.GONE
            !access.available -> {
                b.accessCard.visibility = View.VISIBLE
                b.accessText.setText(R.string.home_unavailable)
                b.accessButton.setText(R.string.home_btn_install)
                b.accessButton.setOnClickListener { host.openHealthConnectStore() }
            }
            else -> {
                b.accessCard.visibility = View.VISIBLE
                b.accessText.text = if (access.none) getString(R.string.home_access_none)
                else getString(R.string.home_access_partial, access.grantedCount, access.required.size)
                b.accessButton.setText(R.string.common_manage_access)
                b.accessButton.setOnClickListener {
                    host.requestHealthPermissions(access.required - access.granted) { vm.refresh() }
                }
            }
        }

        bindMetric(b.cardSteps, s.steps, getString(R.string.common_today)) { v ->
            Triple(Format.number(v), getString(R.string.unit_steps), getString(R.string.home_steps_caption))
        }
        bindMetric(b.cardHeart, s.heartRate, getString(R.string.common_today)) { v ->
            Triple(Format.number(v), getString(R.string.unit_bpm), getString(R.string.home_hr_caption))
        }
        bindMetric(b.cardSleep, s.sleep, getString(R.string.common_last_7_days)) { st ->
            val d = st.avgEffective ?: st.avgTotal
            Triple(
                Format.duration(requireContext(), d), "",
                getString(if (st.avgEffective != null) R.string.home_sleep_caption_effective else R.string.home_sleep_caption_total)
            )
        }
        bindMetric(b.cardOxygen, s.oxygen, getString(R.string.common_last_7_days)) { r ->
            val caption = if (r.time.toLocalDate() == LocalDate.now())
                getString(R.string.home_oxygen_caption_today, Format.time(r.time))
            else getString(R.string.home_oxygen_caption_date, Format.dateTime(r.time))
            Triple(Format.number(r.percentage), getString(R.string.unit_percent), caption)
        }
    }

    /** Ausência de registro nunca vira 0: mostra "—" e explica o motivo. */
    private fun <T> bindMetric(
        card: ViewMetricCardBinding,
        state: LoadState<T>,
        periodHint: String,
        format: (T) -> Triple<String, String, String>
    ) {
        val (value, unit, caption) = when (state) {
            is LoadState.Data -> format(state.value)
            LoadState.Loading -> Triple(getString(R.string.common_placeholder), "", getString(R.string.common_loading))
            LoadState.Empty -> Triple(getString(R.string.common_placeholder), "", "${getString(R.string.common_no_data)} · $periodHint")
            LoadState.NoPermission -> Triple(getString(R.string.common_placeholder), "", getString(R.string.common_no_permission_short))
            is LoadState.Error -> Triple(getString(R.string.common_placeholder), "", getString(R.string.common_error_short))
        }
        card.value.text = value
        card.unit.text = unit
        card.unit.visibility = if (unit.isBlank()) View.GONE else View.VISIBLE
        card.caption.text = caption
        card.root.contentDescription = if (state is LoadState.Data)
            getString(R.string.home_card_cd, card.label.text, "$value $unit".trim(), caption)
        else getString(R.string.home_card_cd_nodata, card.label.text, caption)
    }

    override fun scrollToTop() {
        _b?.scroll?.smoothScrollTo(0, 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}

/** Abas que voltam ao topo quando o item da navegação é tocado de novo. */
interface ScrollableTab {
    fun scrollToTop()
}
