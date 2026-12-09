package com.example.health_app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.google.android.material.color.MaterialColors
import java.text.NumberFormat

// Criar Grafico de Barras
class BarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var data: List<Pair<String, Long?>> = emptyList()

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimary, Color.BLUE)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.GRAY)
        alpha = 120
        strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, resources.displayMetrics)
        textAlign = Paint.Align.CENTER
    }

    fun setData(values: List<Pair<String, Long?>>) {
        data = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (data.isEmpty()) return

        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val top = paddingTop + textPaint.textSize * 1.5f
        val bottom = height - paddingBottom - textPaint.textSize * 2f
        val max = data.maxOf { it.second ?: 0L }.coerceAtLeast(1L)
        val slot = (right - left) / data.size
        val barWidth = slot * 0.6f
        val showValues = data.size <= 10
        val labelStep = if (showValues) 1 else 5
        val format = NumberFormat.getInstance()

        canvas.drawLine(left, bottom, right, bottom, axisPaint)

        data.forEachIndexed { i, (label, value) ->
            val cx = left + slot * i + slot / 2
            if (value != null) {
                val barHeight = (bottom - top) * value / max
                val r = dp(6f).coerceAtMost(barWidth / 2)
                canvas.drawRoundRect(cx - barWidth / 2, bottom - barHeight, cx + barWidth / 2, bottom, r, r, barPaint)
                if (showValues) {
                    canvas.drawText(format.format(value), cx, bottom - barHeight - dp(4f), textPaint)
                }
            }
            if ((data.size - 1 - i) % labelStep == 0) {
                canvas.drawText(label, cx, bottom + textPaint.textSize * 1.3f, textPaint)
            }
        }
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density
}
