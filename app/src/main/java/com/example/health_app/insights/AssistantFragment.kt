package com.example.health_app.insights

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.health_app.R
import com.example.health_app.ScrollableTab
import com.example.health_app.databinding.FragmentAssistantBinding
import com.example.health_app.databinding.ItemChatMessageBinding
import com.example.health_app.databinding.ItemFactBinding
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/** Aba "Assistente": chat com a IA local sobre os registros da semana. */
class AssistantFragment : Fragment(), ScrollableTab {

    private val vm: AssistantViewModel by lazy { ViewModelProvider(this)[AssistantViewModel::class.java] }
    private var _b: FragmentAssistantBinding? = null
    private val b get() = _b!!
    private val adapter = MessageAdapter()

    private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importModel(it) }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssistantBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.messages.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        b.messages.adapter = adapter
        // Sem animação de troca: o texto em streaming muda a cada pedaço e a animação duplicava o balão
        (b.messages.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false

        b.toolbar.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_facts -> showFacts()
                R.id.action_clear -> vm.clear()
                R.id.action_model -> pickModel.launch(arrayOf("*/*"))
            }
            true
        }
        b.btnPickModel.setOnClickListener { pickModel.launch(arrayOf("*/*")) }

        val suggestions = listOf(
            R.string.suggest_summary, R.string.suggest_steps, R.string.suggest_best_day, R.string.suggest_sleep,
            R.string.suggest_bedtime, R.string.suggest_heart, R.string.suggest_oxygen
        )
        suggestions.forEach { res ->
            b.suggestions.addView(Chip(requireContext()).apply {
                text = getString(res)
                setOnClickListener { send(getString(res), summary = res == R.string.suggest_summary) }
            })
        }

        b.btnSend.setOnClickListener {
            if (vm.ui.value.busy) vm.cancel() else send(b.input.text?.toString().orEmpty())
        }
        b.input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND && !vm.ui.value.busy) { send(b.input.text?.toString().orEmpty()); true } else false
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.ui.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshModel() // modelo copiado por adb enquanto a aba estava em segundo plano
    }

    private fun send(text: String, summary: Boolean = false) {
        if (text.isBlank()) return
        vm.send(text, summary, getString(R.string.assistant_blocked), getString(R.string.assistant_too_long))
        b.input.text = null
    }

    private fun render(ui: AssistantUi) {
        val welcome = ChatMessage(-1, Role.ASSISTANT, getString(R.string.assistant_welcome))
        val list = listOf(welcome) + ui.messages
        val atEnd = !b.messages.canScrollVertically(1)
        adapter.submitList(list) { if (atEnd || ui.busy) b.messages.scrollToPosition(list.size - 1) }

        val ready = ui.model is ModelState.Ready
        b.modelCard.isVisible = !ready
        b.modelText.text = when (val m = ui.model) {
            ModelState.Missing -> getString(R.string.assistant_model_missing)
            ModelState.ImportFailed -> getString(R.string.assistant_model_import_failed)
            is ModelState.Importing -> m.progress?.let { getString(R.string.assistant_model_importing_pct, (it * 100).toInt()) }
                ?: getString(R.string.assistant_model_importing)
            is ModelState.Ready -> ""
        }
        val importing = ui.model as? ModelState.Importing
        b.modelProgress.isVisible = importing != null
        b.btnPickModel.isVisible = importing == null
        importing?.progress?.let { b.modelProgress.isIndeterminate = false; b.modelProgress.setProgressCompat((it * 100).toInt(), true) }

        val canAsk = ready && ui.findings != null
        // Sugestões ficam sempre no lugar (sem pular o layout); só desativam enquanto responde
        b.suggestionsScroll.isVisible = canAsk
        for (i in 0 until b.suggestions.childCount) b.suggestions.getChildAt(i).isEnabled = !ui.busy
        b.input.isEnabled = canAsk && !ui.busy
        b.btnSend.isEnabled = canAsk || ui.busy
        b.btnSend.setIconResource(if (ui.busy) R.drawable.ic_stop else R.drawable.ic_send)
        b.btnSend.contentDescription = getString(if (ui.busy) R.string.assistant_stop else R.string.assistant_send)
    }

    private fun showFacts() {
        val findings = vm.ui.value.findings
        val content = layoutInflater.inflate(R.layout.view_facts_dialog, null) as ViewGroup
        val list = content.findViewById<ViewGroup>(R.id.facts)
        if (findings == null) {
            ItemFactBinding.inflate(layoutInflater, list, true).apply { metric.isVisible = false; text.setText(R.string.assistant_facts_loading) }
        } else findings.groupBy { it.metric }.forEach { (metric, items) ->
            items.forEachIndexed { i, f ->
                ItemFactBinding.inflate(layoutInflater, list, true).apply {
                    this.metric.isVisible = i == 0
                    this.metric.text = getString(label(metric))
                    this.metric.setTextColor(requireContext().getColor(color(metric)))
                    text.text = f.text
                }
            }
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.assistant_facts)
            .setView(content)
            .setPositiveButton(R.string.common_ok, null)
            .show()
    }

    override fun scrollToTop() {
        _b?.messages?.smoothScrollToPosition(0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    private fun label(m: Metric) = when (m) {
        Metric.STEPS -> R.string.insights_metric_steps
        Metric.SLEEP -> R.string.insights_metric_sleep
        Metric.HEART_RATE -> R.string.insights_metric_heart
        Metric.OXYGEN -> R.string.insights_metric_oxygen
    }

    private fun color(m: Metric) = when (m) {
        Metric.STEPS -> R.color.hc_activity
        Metric.SLEEP -> R.color.hc_sleep
        Metric.HEART_RATE -> R.color.hc_heart
        Metric.OXYGEN -> R.color.hc_oxygen
    }

    private inner class MessageAdapter : ListAdapter<ChatMessage, MessageAdapter.Holder>(DIFF) {

        inner class Holder(val v: ItemChatMessageBinding) : RecyclerView.ViewHolder(v.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemChatMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val m = getItem(position)
            val ctx = h.v.root.context
            val user = m.role == Role.USER
            val lp = h.v.bubble.layoutParams as FrameLayout.LayoutParams
            lp.gravity = if (user) Gravity.END else Gravity.START
            val side = resources.getDimensionPixelSize(R.dimen.space_8)
            lp.marginStart = if (user) side else 0
            lp.marginEnd = if (user) 0 else side
            h.v.bubble.layoutParams = lp
            h.v.bubble.setCardBackgroundColor(ColorStateList.valueOf(MaterialColors.getColor(h.v.bubble,
                if (user) com.google.android.material.R.attr.colorPrimaryContainer else com.google.android.material.R.attr.colorSurfaceContainerHigh)))
            h.v.text.setTextColor(MaterialColors.getColor(h.v.text,
                if (user) com.google.android.material.R.attr.colorOnPrimaryContainer else com.google.android.material.R.attr.colorOnSurface))

            val st = m.status
            h.v.text.text = m.text
            h.v.text.isVisible = m.text.isNotEmpty()
            val meta: String? = when (st) {
                MessageStatus.Static -> null
                MessageStatus.LoadingModel -> getString(R.string.assistant_loading_model)
                MessageStatus.Writing -> getString(R.string.assistant_writing)
                MessageStatus.Checked -> if (m.sources.isEmpty()) getString(R.string.assistant_checked)
                    else resources.getQuantityString(R.plurals.assistant_checked_sources, m.sources.size, m.sources.size)
                is MessageStatus.Rejected -> getString(R.string.assistant_rejected, st.reason)
                MessageStatus.Failed -> getString(R.string.assistant_failed)
                MessageStatus.Cancelled -> getString(R.string.assistant_cancelled)
            }
            h.v.meta.text = meta
            h.v.meta.isVisible = meta != null
            h.v.meta.setCompoundDrawablesRelativeWithIntrinsicBounds(if (st == MessageStatus.Checked) R.drawable.ic_check_circle_small else 0, 0, 0, 0)
            h.v.meta.setTextColor(MaterialColors.getColor(h.v.meta,
                if (st is MessageStatus.Rejected || st == MessageStatus.Failed) androidx.appcompat.R.attr.colorError
                else com.google.android.material.R.attr.colorOnSurfaceVariant))

            h.v.root.contentDescription = listOfNotNull(
                getString(if (user) R.string.assistant_you else R.string.assistant_ai), m.text.ifEmpty { null }, meta
            ).joinToString(". ")
            h.v.root.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            val sources = m.sources.takeIf { it.isNotEmpty() && (st == MessageStatus.Checked || st is MessageStatus.Rejected) }
            if (st is MessageStatus.Rejected || sources != null) {
                h.v.bubble.setOnClickListener {
                    val body = buildString {
                        if (st is MessageStatus.Rejected) append(st.raw).append("\n\n")
                        sources?.let { list ->
                            append(getString(R.string.assistant_sources_header)).append("\n")
                            list.forEach { append("• ").append(it).append("\n") }
                        }
                    }.trim()
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(if (st is MessageStatus.Rejected) R.string.assistant_rejected_title else R.string.assistant_sources_title)
                        .setMessage(body)
                        .setPositiveButton(R.string.common_ok, null).show()
                }
            } else {
                h.v.bubble.setOnClickListener(null)
                h.v.bubble.isClickable = false
            }
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<ChatMessage>() {
            override fun areItemsTheSame(a: ChatMessage, b: ChatMessage) = a.id == b.id
            override fun areContentsTheSame(a: ChatMessage, b: ChatMessage) = a == b
        }
    }
}
