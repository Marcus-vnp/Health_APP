package com.example.health_app

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.core.widget.doAfterTextChanged
import com.example.health_app.databinding.ActivityFaqBinding
import com.example.health_app.databinding.ItemFaqBinding
import com.example.health_app.ui.BaseActivity
import com.example.health_app.ui.setupExpandable
import com.google.android.material.chip.Chip
import java.text.Normalizer

/** FAQ com busca local, categorias e itens expansíveis. */
class FaqActivity : BaseActivity() {

    private data class Entry(val category: String, val question: Int, val answer: Int)

    private lateinit var b: ActivityFaqBinding
    private var category: String = CAT_ALL
    private val expanded = mutableSetOf<Int>()

    private val entries = listOf(
        Entry(CAT_DATA, R.string.faq_q_sync, R.string.faq_a_sync),
        Entry(CAT_DATA, R.string.faq_q_nodata, R.string.faq_a_nodata),
        Entry(CAT_DATA, R.string.faq_q_stale, R.string.faq_a_stale),
        Entry(CAT_DATA, R.string.faq_q_accuracy, R.string.faq_a_accuracy),
        Entry(CAT_PERMISSIONS, R.string.faq_q_permissions, R.string.faq_a_permissions),
        Entry(CAT_PERMISSIONS, R.string.faq_q_revoke, R.string.faq_a_revoke),
        Entry(CAT_TERMS, R.string.faq_q_bpm, R.string.faq_a_bpm),
        Entry(CAT_TERMS, R.string.faq_q_spo2, R.string.faq_a_spo2),
        Entry(CAT_TERMS, R.string.faq_q_sleep, R.string.faq_a_sleep),
        Entry(CAT_TERMS, R.string.faq_q_average, R.string.faq_a_average),
        Entry(CAT_PRIVACY, R.string.faq_q_report, R.string.faq_a_report),
        Entry(CAT_PRIVACY, R.string.faq_q_privacy, R.string.faq_a_privacy),
        Entry(CAT_PRIVACY, R.string.faq_q_diagnosis, R.string.faq_a_diagnosis),
    )

    private val categories = listOf(
        CAT_ALL to R.string.faq_cat_all,
        CAT_DATA to R.string.faq_cat_data,
        CAT_PERMISSIONS to R.string.faq_cat_permissions,
        CAT_TERMS to R.string.faq_cat_terms,
        CAT_PRIVACY to R.string.faq_cat_privacy,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityFaqBinding.inflate(layoutInflater)
        setContentView(b.root)
        setupToolbar(b.toolbar)

        category = savedInstanceState?.getString(KEY_CAT) ?: intent.getStringExtra(EXTRA_CATEGORY) ?: CAT_ALL
        savedInstanceState?.getIntArray(KEY_OPEN)?.let { expanded.addAll(it.toList()) }

        categories.forEach { (key, label) ->
            val chip = Chip(this, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = getString(label)
                isCheckable = true
                isChecked = key == category
                setEnsureMinTouchTargetSize(true)
                setOnCheckedChangeListener { _, checked -> if (checked) { category = key; render() } }
            }
            b.categories.addView(chip)
        }
        b.search.doAfterTextChanged { render() }
        b.managePermissions.setOnClickListener { openManagePermissions() }
        render()
    }

    private fun normalize(s: String) =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    private fun render() {
        val query = b.search.text?.toString().orEmpty().trim()
        val q = normalize(query)
        val visible = entries.filter { e ->
            (category == CAT_ALL || e.category == category) &&
                (q.isEmpty() || normalize(getString(e.question)).contains(q) || normalize(getString(e.answer)).contains(q))
        }

        b.list.removeAllViews()
        val inflater = LayoutInflater.from(this)
        visible.forEach { e ->
            val item = ItemFaqBinding.inflate(inflater, b.list, true)
            item.question.setText(e.question)
            item.answer.setText(e.answer)
            setupExpandable(item.header, item.answer, item.chevron, expanded = e.question in expanded || q.isNotEmpty()) { open ->
                if (open) expanded += e.question else expanded -= e.question
            }
        }
        b.listCard.visibility = if (visible.isEmpty()) View.GONE else View.VISIBLE
        b.empty.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        b.empty.text = getString(R.string.faq_empty, query)
        b.resultCount.text = getString(R.string.faq_results, visible.size)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_CAT, category)
        outState.putIntArray(KEY_OPEN, expanded.toIntArray())
    }

    companion object {
        const val EXTRA_CATEGORY = "category"
        const val CAT_ALL = "all"
        const val CAT_DATA = "data"
        const val CAT_PERMISSIONS = "permissions"
        const val CAT_TERMS = "terms"
        const val CAT_PRIVACY = "privacy"
        private const val KEY_CAT = "cat"
        private const val KEY_OPEN = "open"
    }
}
