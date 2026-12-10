package com.example.health_app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.google.android.material.color.MaterialColors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Base dos gráficos customizados: grade, eixo Y rotulado, seleção por toque e
 * acessibilidade (cada item é um nó virtual navegável pelo TalkBack / Switch Access).
 */
abstract class ChartBase @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var onSelected: ((Int) -> Unit)? = null
    var selected: Int = -1
        protected set

    protected var accent: Int = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)

    protected val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0)
        strokeWidth = dp(1f)
    }
    protected val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutline, 0)
        strokeWidth = dp(1f)
    }
    protected val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0)
        // em sp: acompanha a escala de fonte do sistema
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    }
    protected val strongLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val a11y = Helper()

    init {
        ViewCompat.setAccessibilityDelegate(this, a11y)
        isFocusable = true
    }

    abstract val itemCount: Int
    protected abstract fun itemBounds(index: Int, out: Rect)
    protected abstract fun itemDescription(index: Int): String
    protected abstract fun indexAt(x: Float, y: Float): Int

    fun setAccentColor(color: Int) {
        accent = color
        invalidate()
    }

    fun select(index: Int) {
        selected = if (index in 0 until itemCount) index else -1
        invalidate()
        if (selected >= 0) {
            onSelected?.invoke(selected)
            a11y.invalidateVirtualView(selected)
        }
    }

    fun clearSelection() {
        selected = -1
        invalidate()
    }

    protected fun dataChanged() {
        selected = -1
        a11y.invalidateRoot()
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Garante espaço para os rótulos quando a fonte do sistema está ampliada
        val minH = (dp(150f) + labelPaint.textSize * 5).toInt()
        val h = resolveSize(max(minH, suggestedMinimumHeight), heightMeasureSpec)
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val finalH = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) max(h, minH) else h
        setMeasuredDimension(w, finalH)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val i = indexAt(event.x, event.y)
                if (i >= 0) select(i)
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun dispatchHoverEvent(event: MotionEvent): Boolean =
        a11y.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    protected fun dp(v: Float) = v * resources.displayMetrics.density

    /** Escala "bonita" para o eixo Y: devolve o passo entre linhas de grade. */
    protected fun niceStep(range: Double, ticks: Int): Double {
        if (range <= 0) return 1.0
        val raw = range / ticks
        val mag = 10.0.pow(floor(log10(raw)))
        val norm = raw / mag
        val nice = when {
            norm <= 1 -> 1.0
            norm <= 2 -> 2.0
            norm <= 2.5 -> 2.5
            norm <= 5 -> 5.0
            else -> 10.0
        }
        return nice * mag
    }

    protected fun ceilTo(v: Double, step: Double) = ceil(v / step) * step
    protected fun floorTo(v: Double, step: Double) = floor(v / step) * step

    protected fun drawYGrid(canvas: Canvas, left: Float, right: Float, top: Float, bottom: Float,
                            lo: Double, hi: Double, step: Double, format: (Double) -> String) {
        labelPaint.textAlign = Paint.Align.RIGHT
        var v = lo
        while (v <= hi + step / 1000) {
            val y = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()
            canvas.drawLine(left, y, right, y, if (v == lo) axisPaint else gridPaint)
            canvas.drawText(format(v), left - dp(6f), y + labelPaint.textSize * 0.35f, labelPaint)
            v += step
        }
    }

    private inner class Helper : ExploreByTouchHelper(this@ChartBase) {
        private val rect = Rect()

        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val i = indexAt(x, y)
            return if (i >= 0) i else INVALID_ID
        }

        override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
            for (i in 0 until itemCount) virtualViewIds.add(i)
        }

        override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
            itemBounds(virtualViewId, rect)
            if (rect.isEmpty) rect.set(0, 0, 1, 1)
            node.setBoundsInParent(rect)
            node.contentDescription = itemDescription(virtualViewId)
            node.isSelected = virtualViewId == selected
            node.addAction(AccessibilityNodeInfoCompat.ACTION_CLICK)
            node.isClickable = true
        }

        override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action == AccessibilityNodeInfoCompat.ACTION_CLICK) {
                select(virtualViewId)
                return true
            }
            return false
        }
    }

}
