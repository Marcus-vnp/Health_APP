package com.example.health_app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import com.example.health_app.data.BpmSample
import com.google.android.material.color.MaterialColors

// Criar grafico de pontos
class DotChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var samples: List<BpmSample> = emptyList()

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
    }

    fun setData(values: List<BpmSample>) {
        samples = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (samples.isEmpty()) return

        val left = paddingLeft + dp(36f)
        val right = width - paddingRight - dp(12f)
        val top = paddingTop + dp(8f)
        val bottom = height - paddingBottom - dp(24f)

        val lo = samples.minOf { it.bpm } - 5f
        val hi = samples.maxOf { it.bpm } + 5f

        canvas.drawLine(left, top, left, bottom, axisPaint)
        canvas.drawLine(left, bottom, right, bottom, axisPaint)

        // eixo Y (bpm)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(hi.toInt().toString(), left - dp(4f), top + textPaint.textSize * 0.8f, textPaint)
        canvas.drawText(lo.toInt().toString(), left - dp(4f), bottom, textPaint)

        // eixo X (horas do dia)
        textPaint.textAlign = Paint.Align.CENTER
        for (h in listOf(0, 6, 12, 18, 24)) {
            val x = left + (right - left) * h / 24f
            canvas.drawText("${h}h", x, height - paddingBottom - dp(6f), textPaint)
        }

        // pontos
        val radius = dp(3f)
        for (s in samples) {
            val minutes = s.time.hour * 60 + s.time.minute + s.time.second / 60f
            val x = left + (right - left) * minutes / 1440f
            val y = bottom - (s.bpm - lo) / (hi - lo) * (bottom - top)
            canvas.drawCircle(x, y, radius, dotPaint)
        }
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density
}
