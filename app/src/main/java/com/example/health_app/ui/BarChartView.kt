package com.example.health_app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Rect
import android.util.AttributeSet
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Gráfico de barras com eixo Y rotulado. Valor null = sem registro (nenhuma barra);
 * 0 registrado aparece como um traço na linha de base, para não ser confundido com ausência.
 */
class BarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ChartBase(context, attrs) {

    data class Bar(val label: String, val value: Double?, val description: String)

    private var bars: List<Bar> = emptyList()
    var axisFormatter: (Double) -> String = { Format.number(it) }
    var valueFormatter: (Double) -> String = { Format.number(it) }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPath = Path()
    private val barRect = RectF()

    // geometria calculada no onDraw e usada pelo toque/acessibilidade
    private var plotLeft = 0f
    private var plotRight = 0f
    private var plotTop = 0f
    private var plotBottom = 0f
    private var yMax = 1.0

    override val itemCount: Int get() = bars.size

    fun setData(values: List<Bar>) {
        bars = values
        dataChanged()
    }

    private fun slot() = if (bars.isEmpty()) 0f else (plotRight - plotLeft) / bars.size

    private fun layoutPlot() {
        val maxValue = bars.mapNotNull { it.value }.maxOrNull() ?: 0.0
        val step = niceStep(max(maxValue, 1.0), 4)
        yMax = max(ceilTo(maxValue, step), step)
        var labelW = 0f
        var v = 0.0
        while (v <= yMax + step / 1000) {
            labelW = max(labelW, labelPaint.measureText(axisFormatter(v))); v += step
        }
        plotLeft = paddingLeft + labelW + dp(10f)
        plotRight = width - paddingRight - dp(4f)
        plotTop = paddingTop + strongLabelPaint.textSize * 1.6f
        plotBottom = height - paddingBottom - labelPaint.textSize * 2f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bars.isEmpty()) return
        layoutPlot()
        val step = niceStep(max(yMax, 1.0), 4)
        drawYGrid(canvas, plotLeft, plotRight, plotTop, plotBottom, 0.0, yMax, step, axisFormatter)

        val slot = slot()
        val barW = min(slot * 0.62f, dp(28f))
        val radius = min(dp(6f), barW / 2)

        // Quantos rótulos do eixo X cabem sem sobrepor
        val maxLabelW = bars.maxOf { labelPaint.measureText(it.label) } + dp(6f)
        val labelEvery = max(1, ceil(maxLabelW / slot).toInt())
        labelPaint.textAlign = Paint.Align.CENTER

        bars.forEachIndexed { i, bar ->
            val cx = plotLeft + slot * i + slot / 2
            val dim = selected >= 0 && i != selected
            barPaint.color = accent
            barPaint.alpha = if (dim) 110 else 255
            val value = bar.value
            if (value != null) {
                if (value <= 0.0) {
                    canvas.drawRect(cx - barW / 2, plotBottom - dp(3f), cx + barW / 2, plotBottom, barPaint)
                } else {
                    val top = (plotBottom - (value / yMax) * (plotBottom - plotTop)).toFloat()
                    // Só os cantos de cima arredondados, numa única forma (sem sobrepor transparências)
                    val r = min(radius, (plotBottom - top) / 2)
                    barPath.reset()
                    barRect.set(cx - barW / 2, top, cx + barW / 2, plotBottom)
                    barPath.addRoundRect(barRect, floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
                    canvas.drawPath(barPath, barPaint)
                }
            }
            if (i == selected && value != null) {
                val top = (plotBottom - (value / yMax) * (plotBottom - plotTop)).toFloat()
                canvas.drawText(valueFormatter(value), cx, top - dp(6f), strongLabelPaint)
            }
            if ((bars.size - 1 - i) % labelEvery == 0) {
                // Mantém o rótulo inteiro dentro da área do gráfico
                val half = labelPaint.measureText(bar.label) / 2
                val lx = cx.coerceIn(paddingLeft + half, width - paddingRight - half)
                canvas.drawText(bar.label, lx, plotBottom + labelPaint.textSize * 1.4f, labelPaint)
            }
        }
    }

    override fun indexAt(x: Float, y: Float): Int {
        if (bars.isEmpty() || plotRight <= plotLeft) return -1
        if (x < plotLeft || x > plotRight) return -1
        return ((x - plotLeft) / slot()).toInt().coerceIn(0, bars.size - 1)
    }

    override fun itemBounds(index: Int, out: Rect) {
        if (plotRight <= plotLeft) layoutPlot()
        val s = slot()
        out.set((plotLeft + s * index).toInt(), plotTop.toInt(), (plotLeft + s * (index + 1)).toInt(), height)
    }

    override fun itemDescription(index: Int): String = bars[index].description
}
