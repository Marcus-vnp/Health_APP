package com.example.health_app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import kotlin.math.abs
import kotlin.math.max

/**
 * Gráfico de pontos ao longo do dia (0h–24h). Os pontos NÃO são ligados por linhas:
 * intervalos sem medição continuam vazios, sem interpolação.
 */
class DotChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : ChartBase(context, attrs) {

    data class Point(val minuteOfDay: Float, val value: Double, val description: String)

    private var points: List<Point> = emptyList()
    var unit: String = ""

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }

    private var plotLeft = 0f
    private var plotRight = 0f
    private var plotTop = 0f
    private var plotBottom = 0f
    private var lo = 0.0
    private var hi = 1.0

    override val itemCount: Int get() = points.size

    fun setData(values: List<Point>) {
        points = values
        dataChanged()
    }

    private fun layoutPlot() {
        val min = points.minOfOrNull { it.value } ?: 0.0
        val max = points.maxOfOrNull { it.value } ?: 1.0
        val step = niceStep(max(max - min + 10, 10.0), 4)
        lo = floorTo(min - 5, step)
        hi = ceilTo(max + 5, step)
        val labelW = max(labelPaint.measureText(Format.number(hi)), labelPaint.measureText(unit))
        plotLeft = paddingLeft + labelW + dp(10f)
        plotRight = width - paddingRight - labelPaint.measureText("24h") / 2 - dp(2f)
        plotTop = paddingTop + labelPaint.textSize * 2f
        plotBottom = height - paddingBottom - labelPaint.textSize * 2f
    }

    private fun xFor(minute: Float) = plotLeft + (plotRight - plotLeft) * minute / 1440f
    private fun yFor(v: Double) = (plotBottom - (v - lo) / (hi - lo) * (plotBottom - plotTop)).toFloat()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty()) return
        layoutPlot()
        val step = niceStep(hi - lo, 4)
        drawYGrid(canvas, plotLeft, plotRight, plotTop, plotBottom, lo, hi, step) { Format.number(it) }

        // unidade acima do eixo Y
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(unit, plotLeft - dp(6f), paddingTop + labelPaint.textSize, labelPaint)

        // eixo X: horas do dia
        labelPaint.textAlign = Paint.Align.CENTER
        for (h in listOf(0, 6, 12, 18, 24)) {
            val x = xFor(h * 60f)
            canvas.drawText(String.format(java.util.Locale.ROOT, "%02dh", h), x, plotBottom + labelPaint.textSize * 1.4f, labelPaint)
        }

        val r = dp(3.5f)
        points.forEachIndexed { i, p ->
            dotPaint.color = accent
            dotPaint.alpha = if (selected >= 0 && i != selected) 110 else 255
            canvas.drawCircle(xFor(p.minuteOfDay), yFor(p.value), r, dotPaint)
        }
        if (selected in points.indices) {
            val p = points[selected]
            ringPaint.color = accent
            val x = xFor(p.minuteOfDay)
            val y = yFor(p.value)
            canvas.drawCircle(x, y, r * 2.2f, ringPaint)
            strongLabelPaint.textAlign = Paint.Align.CENTER
            val text = "${Format.number(p.value)} $unit"
            val half = strongLabelPaint.measureText(text) / 2
            val tx = x.coerceIn(plotLeft + half, plotRight - half)
            canvas.drawText(text, tx, max(y - r * 3, plotTop), strongLabelPaint)
        }
    }

    override fun indexAt(x: Float, y: Float): Int {
        if (points.isEmpty() || plotRight <= plotLeft) return -1
        var best = -1
        var bestD = Float.MAX_VALUE
        points.forEachIndexed { i, p ->
            val d = abs(xFor(p.minuteOfDay) - x)
            if (d < bestD) { bestD = d; best = i }
        }
        return if (bestD <= dp(24f)) best else -1
    }

    override fun itemBounds(index: Int, out: Rect) {
        if (plotRight <= plotLeft) layoutPlot()
        val p = points[index]
        val x = xFor(p.minuteOfDay).toInt()
        val y = yFor(p.value).toInt()
        val h = dp(24f).toInt()
        out.set(x - h, y - h, x + h, y + h)
    }

    override fun itemDescription(index: Int): String = points[index].description
}
