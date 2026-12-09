package com.example.health_app

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.ColorUtils
import com.example.health_app.data.BpmSample
import com.example.health_app.data.HealthReport
import com.example.health_app.data.LoadState
import com.example.health_app.data.StepsStats
import com.example.health_app.data.valueOrNull
import com.example.health_app.ui.formatDuration
import java.io.ByteArrayOutputStream
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

// ---- Página (A4 em pontos) e áreas ----
private const val PAGE_W = 595
private const val PAGE_H = 842
private const val MARGIN = 40f
private const val CONTENT_W = PAGE_W - 2 * MARGIN
private const val BOTTOM = PAGE_H - 60f   // limite do conteúdo (acima do rodapé)
private const val TOP_NEXT = 64f          // início do conteúdo nas páginas 2+
private const val BAND_H = 92f            // faixa de título da página 1

// ---- Paleta: uma cor de destaque por módulo ----
private object Pal {
    val INK = 0xFF1C1B1F.toInt()
    val MUTED = 0xFF5F6368.toInt()
    val LINE = 0xFFDADCE0.toInt()
    val CARD = 0xFFF1F4F4.toInt()
    val BAND = 0xFF004D40.toInt()
    val STEPS = 0xFF00796B.toInt()
    val HEART = 0xFFC62828.toInt()
    val SLEEP = 0xFF3949AB.toInt()
    val OXYGEN = 0xFF0277BD.toInt()
}

private data class Stat(
    val label: String,
    val value: String,
    val note: String = "",
    val color: Int = Pal.INK
)

class ReportPdfBuilder(private val report: HealthReport) {

    private val locale: Locale = Locale.getDefault()
    private val number: NumberFormat = NumberFormat.getInstance(locale)
    private val dayFmt = DateTimeFormatter.ofPattern("dd/MM")
    private val dateTimeFmt = DateTimeFormatter.ofPattern("dd/MM HH:mm")
    private val fullFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm")

    fun build(): ByteArray {
        // 1ª passada: só para descobrir o total de páginas ("Página X de Y")
        val counter = PdfDocument()
        val totalPages = try {
            Renderer(counter, 0).draw()
        } finally {
            counter.close()
        }

        // 2ª passada: documento final
        val doc = PdfDocument()
        try {
            Renderer(doc, totalPages).draw()
            val out = ByteArrayOutputStream()
            doc.writeTo(out)
            return out.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun paint(size: Float, color: Int, bold: Boolean = false) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

    private fun fitted(text: String, maxWidth: Float, size: Float, color: Int, bold: Boolean = false): Paint {
        val p = paint(size, color, bold)
        while (p.measureText(text) > maxWidth && p.textSize > 7f) p.textSize -= 0.5f
        return p
    }

    private fun wrap(text: String, p: Paint, maxWidth: Float): List<String> {
        val lines = mutableListOf<String>()
        var current = ""
        for (word in text.split(" ")) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (current.isEmpty() || p.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                lines.add(current)
                current = word
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        return lines
    }

    private fun niceMax(v: Long): Long {
        if (v <= 10) return 10
        val magnitude = 10.0.pow(floor(log10(v.toDouble())))
        val factor = listOf(1.0, 2.0, 4.0, 5.0, 10.0).first { it * magnitude >= v }
        return (factor * magnitude).toLong()
    }

    private fun message(state: LoadState<*>, empty: String): String = when (state) {
        LoadState.NoPermission -> "Permissão do Health Connect não concedida para este dado."
        is LoadState.Error -> "Não foi possível ler os dados: ${state.message}"
        LoadState.Empty, LoadState.Loading, is LoadState.Data<*> -> empty
    }

    private fun weekdayName(day: java.time.DayOfWeek) =
        day.getDisplayName(TextStyle.FULL, locale).replaceFirstChar { it.titlecase(locale) }

    private inner class Renderer(private val doc: PdfDocument, private val totalPages: Int) {

        private var page: PdfDocument.Page? = null
        private lateinit var canvas: Canvas
        private var y = 0f
        private var pageNumber = 0

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        private val h2 = paint(15f, Pal.INK, true)
        private val sub = paint(11f, Pal.INK, true)
        private val body = paint(10f, Pal.INK)
        private val bodyMuted = paint(10f, Pal.MUTED)
        private val tiny = paint(8f, Pal.MUTED)
        private val tableHead = paint(9.5f, 0xFFFFFFFF.toInt(), true)

        fun draw(): Int {
            newPage()
            summary()
            stepsSection()
            heartRateSection()
            oxygenSection()
            sleepSection()
            finishPage()
            return pageNumber
        }

        private fun newPage() {
            finishPage()
            pageNumber++
            val info = PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNumber).create()
            val p = doc.startPage(info)
            page = p
            canvas = p.canvas
            if (pageNumber == 1) titleBand() else runningHeader()
        }

        private fun finishPage() {
            page?.let {
                footer()
                doc.finishPage(it)
            }
            page = null
        }

        private fun ensure(height: Float) {
            if (y + height > BOTTOM) newPage()
        }

        private fun titleBand() {
            fill.color = Pal.BAND
            canvas.drawRect(0f, 0f, PAGE_W.toFloat(), BAND_H, fill)
            text("Relatório de Saúde", MARGIN, 44f, paint(24f, 0xFFFFFFFF.toInt(), true))
            val light = paint(10.5f, 0xFFCDE7E2.toInt())
            text("Health APP  ·  resumo das métricas do aplicativo", MARGIN, 66f, light)
            text("Gerado em ${fullFmt.format(report.generatedAt)}", PAGE_W - MARGIN, 66f, light, Paint.Align.RIGHT)
            y = BAND_H + 22f
        }

        private fun runningHeader() {
            text("Relatório de Saúde", MARGIN, 34f, tiny)
            text(fullFmt.format(report.generatedAt), PAGE_W - MARGIN, 34f, tiny, Paint.Align.RIGHT)
            stroke.color = Pal.LINE
            canvas.drawLine(MARGIN, 42f, PAGE_W - MARGIN, 42f, stroke)
            y = TOP_NEXT
        }

        private fun footer() {
            stroke.color = Pal.LINE
            canvas.drawLine(MARGIN, PAGE_H - 46f, PAGE_W - MARGIN, PAGE_H - 46f, stroke)
            text(
                "Relatório gerado automaticamente pelo Health APP. Não substitui avaliação médica.",
                MARGIN, PAGE_H - 30f, tiny
            )
            val label = if (totalPages > 0) "Página $pageNumber de $totalPages" else "Página $pageNumber"
            text(label, PAGE_W - MARGIN, PAGE_H - 30f, tiny, Paint.Align.RIGHT)
        }

        // ---------------- primitivas

        private fun text(s: String, x: Float, baseline: Float, p: Paint, align: Paint.Align = Paint.Align.LEFT) {
            p.textAlign = align
            canvas.drawText(s, x, baseline, p)
        }

        private fun rect(x: Float, top: Float, w: Float, h: Float, color: Int, radius: Float = 8f) {
            fill.color = color
            canvas.drawRoundRect(x, top, x + w, top + h, radius, radius, fill)
        }

        private fun dashedLine(x1: Float, x2: Float, lineY: Float, color: Int) {
            stroke.color = color
            stroke.strokeWidth = 1f
            stroke.pathEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)
            canvas.drawLine(x1, lineY, x2, lineY, stroke)
            stroke.pathEffect = null
            stroke.strokeWidth = 0.8f
        }

        // ---------------- blocos de layout

        private fun section(title: String, color: Int) {
            ensure(90f) // título + ao menos o primeiro bloco
            y += 10f
            rect(MARGIN, y, 4f, 18f, color, 2f)
            text(title, MARGIN + 12f, y + 14f, h2)
            y += 32f
        }

        private fun subtitle(title: String) {
            ensure(70f)
            text(title, MARGIN, y + 11f, sub)
            y += 20f
        }

        private fun emptyBox(message: String) {
            val lines = wrap(message, bodyMuted, CONTENT_W - 24f)
            val h = lines.size * 14f + 18f
            ensure(h + 10f)
            rect(MARGIN, y, CONTENT_W, h, Pal.CARD)
            lines.forEachIndexed { i, line -> text(line, MARGIN + 12f, y + 19f + i * 14f, bodyMuted) }
            y += h + 12f
        }

        private fun caption(textValue: String) {
            val lines = wrap(textValue, tiny, CONTENT_W)
            ensure(lines.size * 11f + 8f)
            lines.forEach { line ->
                text(line, MARGIN, y + 8f, tiny)
                y += 11f
            }
            y += 8f
        }

        private fun statRow(items: List<Stat>, big: Boolean = false, columns: Int = items.size) {
            val gap = 10f
            val w = (CONTENT_W - gap * (columns - 1)) / columns
            val hasNote = items.any { it.note.isNotEmpty() }
            val h = when {
                big -> 80f
                hasNote -> 62f
                else -> 50f
            }
            ensure(h + 12f)
            items.forEachIndexed { i, s ->
                val x = MARGIN + i * (w + gap)
                rect(x, y, w, h, ColorUtils.setAlphaComponent(s.color, 24))
                text(s.label, x + 12f, y + 18f, fitted(s.label, w - 24f, 9f, Pal.MUTED))
                val valueSize = if (big) 20f else 14f
                text(s.value, x + 12f, y + if (big) 46f else 38f, fitted(s.value, w - 24f, valueSize, s.color, true))
                if (s.note.isNotEmpty()) {
                    text(s.note, x + 12f, y + if (big) 66f else 54f, fitted(s.note, w - 24f, 8.5f, Pal.MUTED))
                }
            }
            y += h + 10f
        }

        private fun table(headers: List<String>, weights: List<Float>, rows: List<List<String>>, color: Int) {
            val headH = 22f
            val rowH = 18f
            val total = weights.sum()
            val colX = ArrayList<Float>()
            var acc = MARGIN
            for (w in weights) {
                colX.add(acc)
                acc += CONTENT_W * w / total
            }

            fun drawHeader() {
                rect(MARGIN, y, CONTENT_W, headH, color, 4f)
                headers.forEachIndexed { i, hd -> text(hd, colX[i] + 8f, y + 15f, tableHead) }
                y += headH
            }

            ensure(headH + rowH * 2)
            drawHeader()
            rows.forEachIndexed { i, row ->
                if (y + rowH > BOTTOM) {
                    newPage()
                    drawHeader() // repete o cabeçalho na nova página
                }
                if (i % 2 == 0) rect(MARGIN, y, CONTENT_W, rowH, ColorUtils.setAlphaComponent(color, 16), 0f)
                row.forEachIndexed { c, cell -> text(cell, colX[c] + 8f, y + 13f, body) }
                y += rowH
            }
            y += 12f
        }

        private fun barChart(data: List<Pair<String, Long?>>, average: Double?, color: Int) {
            if (data.isEmpty()) return
            val h = 150f
            ensure(h + 26f)

            val left = MARGIN + 40f
            val right = MARGIN + CONTENT_W
            val top = y + 8f
            val bottom = y + h - 20f

            val highest = max(data.maxOf { it.second ?: 0L }, average?.toLong() ?: 0L)
            val axisMax = niceMax(highest)

            // grade horizontal: 0, metade e topo
            for (i in 0..2) {
                val gy = bottom - (bottom - top) * i / 2f
                stroke.color = Pal.LINE
                canvas.drawLine(left, gy, right, gy, stroke)
                text(number.format(axisMax * i / 2), left - 6f, gy + 3f, tiny, Paint.Align.RIGHT)
            }

            val slot = (right - left) / data.size
            val barWidth = slot * 0.62f
            val showValues = data.size <= 10
            val labelStep = if (showValues) 1 else 5
            val valuePaint = paint(8f, Pal.INK, true)

            data.forEachIndexed { i, (label, value) ->
                val cx = left + slot * i + slot / 2f
                if (value != null) {
                    val barHeight = (bottom - top) * value / axisMax
                    fill.color = color
                    canvas.drawRect(cx - barWidth / 2f, bottom - barHeight, cx + barWidth / 2f, bottom, fill)
                    if (showValues) text(number.format(value), cx, bottom - barHeight - 3f, valuePaint, Paint.Align.CENTER)
                }
                if ((data.size - 1 - i) % labelStep == 0) {
                    text(label, cx, bottom + 12f, tiny, Paint.Align.CENTER)
                }
            }

            if (average != null) {
                val ay = bottom - (bottom - top) * (average.toFloat() / axisMax)
                dashedLine(left, right, ay, Pal.INK)
                text("média ${number.format(average.roundToInt())}", right, ay - 3f, paint(8f, Pal.INK, true), Paint.Align.RIGHT)
            }

            y += h
            caption("Dias sem barra não têm registro. A linha tracejada é a média dos dias com registro.")
        }

        private fun scatterChart(samples: List<BpmSample>, average: Double, color: Int) {
            if (samples.isEmpty()) return
            val h = 170f
            ensure(h + 26f)

            val left = MARGIN + 40f
            val right = MARGIN + CONTENT_W - 8f
            val top = y + 8f
            val bottom = y + h - 20f

            val lo = ((samples.minOf { it.bpm } - 5) / 10) * 10
            val hi = ((samples.maxOf { it.bpm } + 5 + 9) / 10) * 10
            val range = (hi - lo).toFloat()

            // grade horizontal a cada 20 bpm
            var v = lo
            while (v <= hi) {
                val gy = bottom - (bottom - top) * (v - lo) / range
                stroke.color = Pal.LINE
                canvas.drawLine(left, gy, right, gy, stroke)
                text("$v", left - 6f, gy + 3f, tiny, Paint.Align.RIGHT)
                v += 20
            }

            // grade vertical e rótulos de hora
            for (hour in listOf(0, 6, 12, 18, 24)) {
                val gx = left + (right - left) * hour / 24f
                stroke.color = Pal.LINE
                canvas.drawLine(gx, top, gx, bottom, stroke)
                text("${hour}h", gx, bottom + 12f, tiny, Paint.Align.CENTER)
            }

            // cada medição é um ponto isolado
            fill.color = ColorUtils.setAlphaComponent(color, 150)
            for (s in samples) {
                val minutes = s.time.hour * 60 + s.time.minute + s.time.second / 60f
                val px = left + (right - left) * minutes / 1440f
                val py = bottom - (bottom - top) * (s.bpm - lo) / range
                canvas.drawCircle(px, py, 2.2f, fill)
            }

            val ay = bottom - (bottom - top) * (average.toFloat() - lo) / range
            dashedLine(left, right, ay, Pal.INK)
            text("média ${average.roundToInt()} bpm", right, ay - 3f, paint(8f, Pal.INK, true), Paint.Align.RIGHT)

            y += h
            caption("Cada ponto é uma medição. Intervalos sem pontos não têm registro.")
        }

        // ---------------- seções

        private fun summary() {
            section("Resumo", Pal.BAND)

            val bpm = report.heartRate.valueOrNull()?.average
            val sleep7 = report.sleep7
            val oxygen = report.oxygen.valueOrNull()

            statRow(
                listOf(
                    Stat(
                        "Passos hoje",
                        report.stepsToday?.let { number.format(it) } ?: "--",
                        if (report.stepsToday == null) "sem registros" else "",
                        Pal.STEPS
                    ),
                    Stat(
                        "BPM médio hoje",
                        bpm?.let { "${it.roundToInt()} bpm" } ?: "--",
                        if (bpm == null) "sem registros" else "",
                        Pal.HEART
                    ),
                    Stat(
                        "Sono médio (7 dias)",
                        sleep7?.let { formatDuration(it.avgEffective ?: it.avgTotal) } ?: "--",
                        when {
                            sleep7 == null -> "sem registros"
                            sleep7.avgEffective == null -> "duração total (sem estágios)"
                            else -> "sono efetivo"
                        },
                        Pal.SLEEP
                    ),
                    Stat(
                        "Oxigênio (última medição)",
                        oxygen?.let { "${it.percentage}%" } ?: "--",
                        if (oxygen == null) "sem registros" else "",
                        Pal.OXYGEN
                    )
                ),
                big = true
            )
        }

        private fun stepsSection() {
            ensure(310f) // título da seção + bloco de 7 dias juntos
            section("Atividade física", Pal.STEPS)
            stepsBlock("Últimos 7 dias", report.steps7)
            stepsBlock("Últimos 30 dias", report.steps30)
        }

        private fun stepsBlock(title: String, state: LoadState<StepsStats>) {
            ensure(270f) // estatísticas e gráfico do período ficam na mesma página
            subtitle(title)
            when (state) {
                is LoadState.Data -> {
                    val s = state.value
                    val withData = s.days.count { it.steps != null }
                    statRow(
                        listOf(
                            Stat(
                                "Média diária",
                                "${number.format(s.averagePerDay.roundToInt())} passos",
                                "$withData de ${s.days.size} dias com registro",
                                Pal.STEPS
                            ),
                            Stat(
                                "Dia da semana mais movimentado",
                                weekdayName(s.busiestWeekday),
                                "média de ${number.format(s.busiestWeekdayAverage.roundToInt())} passos",
                                Pal.STEPS
                            )
                        )
                    )
                    barChart(s.days.map { dayFmt.format(it.date) to it.steps }, s.averagePerDay, Pal.STEPS)
                }
                else -> emptyBox(message(state, "Sem registros de passos neste período."))
            }
        }

        private fun heartRateSection() {
            ensure(300f)
            section("Frequência cardíaca (hoje)", Pal.HEART)
            when (val state = report.heartRate) {
                is LoadState.Data -> {
                    val s = state.value
                    statRow(
                        listOf(
                            Stat("Média", "${s.average.roundToInt()} bpm", color = Pal.HEART),
                            Stat("Menor", "${s.min} bpm", color = Pal.HEART),
                            Stat("Maior", "${s.max} bpm", color = Pal.HEART),
                            Stat("Medições", "${s.samples.size}", color = Pal.HEART)
                        )
                    )
                    scatterChart(s.samples, s.average, Pal.HEART)
                }
                else -> emptyBox(message(state, "Nenhuma medição de frequência cardíaca registrada hoje."))
            }
        }

        private fun oxygenSection() {
            ensure(150f)
            section("Saturação de oxigênio", Pal.OXYGEN)
            when (val state = report.oxygen) {
                is LoadState.Data -> {
                    val o = state.value
                    statRow(
                        listOf(
                            Stat(
                                "Última medição (últimos 7 dias)",
                                "${o.percentage}%",
                                "em ${fullFmt.format(o.time)}",
                                Pal.OXYGEN
                            )
                        ),
                        columns = 2
                    )
                }
                else -> emptyBox(message(state, "Nenhuma medição de oxigênio nos últimos 7 dias."))
            }
        }

        private fun sleepSection() {
            section("Sono (últimos 30 dias)", Pal.SLEEP)
            when (val state = report.sleep30) {
                is LoadState.Data -> {
                    val s = state.value
                    statRow(
                        listOf(
                            Stat(
                                "Duração média da sessão (total)",
                                formatDuration(s.avgTotal),
                                "${s.sessions.size} sessões no período",
                                Pal.SLEEP
                            ),
                            Stat(
                                "Duração média de sono efetivo",
                                s.avgEffective?.let { formatDuration(it) } ?: "--",
                                if (s.avgEffective == null) "sem estágios registrados" else "apenas estágios de sono",
                                Pal.SLEEP
                            )
                        )
                    )
                    statRow(
                        listOf(
                            Stat(
                                "Horário médio de início",
                                s.avgStart.format(DateTimeFormatter.ofPattern("HH:mm")),
                                "variação de ±${s.startVariationMinutes} min",
                                Pal.SLEEP
                            ),
                            Stat(
                                "Horário médio de término",
                                s.avgEnd.format(DateTimeFormatter.ofPattern("HH:mm")),
                                "variação de ±${s.endVariationMinutes} min",
                                Pal.SLEEP
                            )
                        )
                    )

                    subtitle("Sessões (mais recentes primeiro)")
                    table(
                        listOf("Início", "Término", "Duração total", "Sono efetivo"),
                        listOf(1f, 1f, 1f, 1f),
                        s.sessions.asReversed().map {
                            listOf(
                                dateTimeFmt.format(it.start),
                                dateTimeFmt.format(it.end),
                                formatDuration(it.total),
                                it.effective?.let { e -> formatDuration(e) } ?: "sem estágios"
                            )
                        },
                        Pal.SLEEP
                    )

                    subtitle("Média por semana")
                    table(
                        listOf("Semana", "Sessões", "Total médio", "Efetivo médio"),
                        listOf(1.4f, 0.8f, 1f, 1f),
                        s.weekly.asReversed().map {
                            listOf(
                                "Semana de ${dayFmt.format(it.weekStart)}",
                                "${it.sessions}",
                                formatDuration(it.avgTotal),
                                it.avgEffective?.let { e -> formatDuration(e) } ?: "sem estágios"
                            )
                        },
                        Pal.SLEEP
                    )
                    caption(
                        "Sessões que cruzam a meia-noite aparecem com a data de início e a de término. " +
                            "Sono efetivo considera só os estágios de sono; a duração total é a da sessão inteira."
                    )
                }
                else -> emptyBox(message(state, "Nenhuma sessão de sono registrada nos últimos 30 dias."))
            }
        }
    }
}
