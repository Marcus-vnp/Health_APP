package com.example.health_app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ImageView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.example.health_app.R
import com.example.health_app.databinding.ItemValueRowBinding
import com.example.health_app.databinding.ViewListRowBinding
import com.example.health_app.databinding.ViewStatTileBinding

/** Colunas da grade: 1 quando a tela é estreita ou a fonte está muito ampliada (reflow). */
fun android.content.Context.gridColumns(preferred: Int = 2): Int {
    val c = resources.configuration
    return if (c.screenWidthDp / c.fontScale < 300) 1 else preferred
}

/** Marca um item da grade para ocupar a linha inteira. */
const val FULL_ROW = "full_row"

/**
 * Organiza os filhos de um LinearLayout vertical em linhas de [columns] itens com a
 * mesma largura. Itens com tag [FULL_ROW] ocupam a linha toda. Pode ser chamado de novo.
 */
fun LinearLayout.adaptColumns(preferred: Int = 2) {
    val columns = context.gridColumns(preferred)
    // Recolhe os itens (eles podem já estar dentro de linhas criadas antes)
    val items = mutableListOf<View>()
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        if (child.getTag(R.id.grid_row) == true) {
            val row = child as LinearLayout
            for (j in 0 until row.childCount) items += row.getChildAt(j)
            row.removeAllViews()
        } else items += child
    }
    removeAllViews()
    var row: LinearLayout? = null
    for (item in items) {
        val full = item.tag == FULL_ROW || columns == 1
        if (row == null || full || row.childCount >= columns) {
            row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setTag(R.id.grid_row, true)
                isBaselineAligned = false
            }
            addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val old = item.layoutParams as? ViewGroup.MarginLayoutParams
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        if (old != null) lp.setMargins(old.leftMargin, old.topMargin, old.rightMargin, old.bottomMargin)
        row.addView(item, lp)
        if (full) row = null
    }
    // Última linha incompleta: completa com espaço vazio para manter a largura das colunas
    if (row != null && row.childCount < columns && row.getChildAt(0)?.tag != FULL_ROW) {
        repeat(columns - row.childCount) { row.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f)) }
    }
}

/** Bloco de valor: o TalkBack lê rótulo, valor e nota juntos. */
fun ViewStatTileBinding.set(label: CharSequence, value: CharSequence, note: CharSequence? = null, spoken: CharSequence? = null) {
    this.label.text = label
    this.value.text = value
    this.note.text = note
    this.note.visibility = if (note.isNullOrBlank()) View.GONE else View.VISIBLE
    root.contentDescription = listOfNotNull(label, spoken ?: value, note).joinToString(". ")
}

fun ViewListRowBinding.set(icon: Int, iconTint: Int?, title: CharSequence, subtitle: CharSequence?, onClick: (() -> Unit)?) {
    this.icon.setImageResource(icon)
    if (iconTint != null) this.icon.imageTintList = android.content.res.ColorStateList.valueOf(iconTint)
    this.title.text = title
    this.subtitle.text = subtitle
    this.subtitle.visibility = if (subtitle.isNullOrBlank()) View.GONE else View.VISIBLE
    chevron.visibility = if (onClick == null) View.GONE else View.VISIBLE
    root.isClickable = onClick != null
    root.isFocusable = true
    if (onClick != null) {
        root.setOnClickListener { onClick() }
        root.markAsButton()
    } else {
        root.setOnClickListener(null)
    }
}

fun ViewGroup.addValueRow(label: CharSequence, value: CharSequence, sub: CharSequence? = null): ItemValueRowBinding {
    val row = ItemValueRowBinding.inflate(LayoutInflater.from(context), this, true)
    row.label.text = label
    row.value.text = value
    row.sub.text = sub
    row.sub.visibility = if (sub.isNullOrBlank()) View.GONE else View.VISIBLE
    return row
}

/** Faz o TalkBack anunciar o elemento como botão. */
fun View.markAsButton() {
    ViewCompat.setAccessibilityDelegate(this, object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    })
}

/** Cabeçalho expansível com estado "expandido/recolhido" anunciado pelo leitor de tela. Sem animação. */
fun setupExpandable(header: View, body: View, chevron: ImageView, expanded: Boolean = false, onToggle: ((Boolean) -> Unit)? = null) {
    val ctx = header.context
    fun apply(open: Boolean) {
        body.visibility = if (open) View.VISIBLE else View.GONE
        chevron.rotation = if (open) 180f else 0f
        ViewCompat.setStateDescription(header, ctx.getString(if (open) R.string.state_expanded else R.string.state_collapsed))
    }
    apply(expanded)
    header.markAsButton()
    header.setOnClickListener {
        val open = body.visibility != View.VISIBLE
        apply(open)
        onToggle?.invoke(open)
    }
}

/** Alterna gráfico ↔ lista (alternativa textual navegável). */
fun setupChartListToggle(toggle: com.google.android.material.button.MaterialButton, chart: View, list: View, selection: View, showList: Boolean, onChange: (Boolean) -> Unit) {
    fun apply(asList: Boolean) {
        chart.visibility = if (asList) View.GONE else View.VISIBLE
        selection.visibility = if (asList) View.GONE else View.VISIBLE
        list.visibility = if (asList) View.VISIBLE else View.GONE
        toggle.setText(if (asList) R.string.common_show_chart else R.string.common_show_list)
        toggle.setIconResource(if (asList) R.drawable.ic_bar_chart else R.drawable.ic_list)
    }
    apply(showList)
    toggle.setOnClickListener {
        val next = list.visibility != View.VISIBLE
        apply(next)
        onChange(next)
    }
}
