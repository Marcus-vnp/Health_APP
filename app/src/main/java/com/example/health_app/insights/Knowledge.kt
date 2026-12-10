package com.example.health_app.insights

import com.example.health_app.data.HeartRateStats
import com.example.health_app.data.LoadState
import com.example.health_app.data.OxygenStats
import com.example.health_app.data.SleepStats
import com.example.health_app.data.StepsStats
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * RAG local: os registros completos viram pequenos documentos de texto ("chunks"); a cada pergunta,
 * o [Retriever] escolhe os mais relevantes e só eles vão para o modelo (que tem contexto curto).
 *
 * A busca é por assunto, datas e palavras, sem embeddings: para dados estruturados com datas
 * ("ontem", "segunda", "05/12", "semana passada"), isso acerta mais do que similaridade de vetores
 * e não exige um segundo modelo no aparelho.
 */
enum class DocKind { SUMMARY, DAY, WEEK, MONTH }

data class Doc(
    val metric: Metric,
    val kind: DocKind,
    val text: String,
    val from: LocalDate? = null,      // período que o documento cobre
    val to: LocalDate? = null,
    val value: Double? = null         // valor principal, para "mais/menos" (null = sem registro)
)

object KnowledgeBase {
    private val locale = Locale.forLanguageTag("pt-BR")
    private fun n(v: Number) = NumberFormat.getIntegerInstance(locale).format(v)
    private fun n(v: Double) = n(v.roundToInt())
    private fun day(d: LocalDate) =
        "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).trimEnd('.')}, ${d.format(DateTimeFormatter.ofPattern("dd/MM"))}"
    private fun hhmm(t: java.time.LocalTime) = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    private val dur = InsightRules::duration

    fun build(
        today: LocalDate,
        weekFindings: List<Finding>,
        steps30: LoadState<StepsStats>,
        sleep30: LoadState<SleepStats>,
        heartToday: LoadState<HeartRateStats>,
        oxygen30: LoadState<OxygenStats>
    ): List<Doc> = buildList {
        // Resumo da semana (as mesmas frases do resumo), sempre candidatos
        weekFindings.forEach { add(Doc(it.metric, DocKind.SUMMARY, it.text, today.minusDays(6), today)) }

        (steps30 as? LoadState.Data)?.value?.let { s ->
            s.days.forEach { d ->
                add(Doc(Metric.STEPS, DocKind.DAY,
                    if (d.steps == null) "${day(d.date)}: sem registro de passos." else "${day(d.date)}: ${n(d.steps)} passos.",
                    d.date, d.date, d.steps?.toDouble()))
            }
            s.days.groupBy { it.date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }.forEach { (monday, days) ->
                val values = days.mapNotNull { it.steps }
                if (values.isNotEmpty()) add(Doc(Metric.STEPS, DocKind.WEEK,
                    "Semana de ${day(monday)}: média de ${n(values.average())} passos por dia (${values.size} dias com registro).",
                    days.first().date, days.last().date, values.average()))
            }
            add(Doc(Metric.STEPS, DocKind.MONTH,
                "Últimos 30 dias: média de ${n(s.averagePerDay)} passos por dia; ${s.days.count { it.steps != null }} dias com registro; " +
                    "${s.busiestWeekday.getDisplayName(TextStyle.FULL, locale)} foi o dia da semana mais movimentado (média de ${n(s.busiestWeekdayAverage)} passos).",
                s.days.first().date, today))
        }

        (sleep30 as? LoadState.Data)?.value?.let { s ->
            s.sessions.forEach { x ->
                val eff = x.effective?.let { ", sono efetivo de ${dur(it)}" } ?: ", sem estágios de sono registrados"
                add(Doc(Metric.SLEEP, DocKind.DAY,
                    "Noite de ${day(x.start.toLocalDate())}: dormiu às ${hhmm(x.start.toLocalTime())} e acordou às ${hhmm(x.end.toLocalTime())} (${day(x.end.toLocalDate())}); sessão de ${dur(x.total)}$eff.",
                    x.start.toLocalDate(), x.end.toLocalDate(), x.total.toMinutes().toDouble()))
            }
            s.weekly.forEach { w ->
                val eff = w.avgEffective?.let { ", sono efetivo médio de ${dur(it)}" } ?: ""
                add(Doc(Metric.SLEEP, DocKind.WEEK,
                    "Semana de ${day(w.weekStart)}: ${w.sessions} noites; duração média da sessão de ${dur(w.avgTotal)}$eff.",
                    w.weekStart, w.weekStart.plusDays(6), w.avgTotal.toMinutes().toDouble()))
            }
            add(Doc(Metric.SLEEP, DocKind.MONTH,
                "Últimos 30 dias: ${s.sessions.size} noites com registro; duração média da sessão de ${dur(s.avgTotal)}; " +
                    "horário médio de dormir ${hhmm(s.avgStart)} e de acordar ${hhmm(s.avgEnd)}.",
                today.minusDays(29), today))
        }

        (heartToday as? LoadState.Data)?.value?.let { h ->
            h.samples.groupBy { it.time.hour }.forEach { (hour, list) ->
                val avg = list.map { it.bpm }.average()
                add(Doc(Metric.HEART_RATE, DocKind.DAY,
                    "Hoje entre ${String.format(Locale.ROOT, "%02d", hour)}h e ${String.format(Locale.ROOT, "%02d", hour + 1)}h: média de ${n(avg)} bpm (mínima ${list.minOf { it.bpm }}, máxima ${list.maxOf { it.bpm }}, ${list.size} medições).",
                    today, today, avg))
            }
        }

        (oxygen30 as? LoadState.Data)?.value?.let { o ->
            o.readings.forEach { r ->
                add(Doc(Metric.OXYGEN, DocKind.DAY,
                    "SpO₂ em ${day(r.time.toLocalDate())} às ${hhmm(r.time.toLocalTime())}: ${r.percentage}%.",
                    r.time.toLocalDate(), r.time.toLocalDate(), r.percentage.toDouble()))
            }
            add(Doc(Metric.OXYGEN, DocKind.MONTH,
                "Últimos 30 dias: ${o.readings.size} medições de SpO₂; média de ${n(o.average)}%, menor ${o.min}% e maior ${o.max}%.",
                today.minusDays(29), today))
        }
    }
}

object Retriever {

    const val DEFAULT_BUDGET = 1400   // caracteres de contexto: cabe com folga em ~1.000 tokens

    private val WEEKDAYS = mapOf(
        "segunda" to DayOfWeek.MONDAY, "terca" to DayOfWeek.TUESDAY, "quarta" to DayOfWeek.WEDNESDAY,
        "quinta" to DayOfWeek.THURSDAY, "sexta" to DayOfWeek.FRIDAY, "sabado" to DayOfWeek.SATURDAY,
        "domingo" to DayOfWeek.SUNDAY
    )
    private val MOST = listOf("mais", "maior", "melhor", "maxim", "recorde", "longa", "longo")
    private val LEAST = listOf("menos", "menor", "pior", "minim", "curta", "curto")

    /** Período citado na pergunta, ou null se não houver data. */
    fun dateRange(question: String, today: LocalDate): ClosedRange<LocalDate>? {
        val q = " " + OutputGuard.strip(question) + " "
        Regex("""(\d{1,2})/(\d{1,2})""").find(q)?.let { m ->
            val (d, mo) = m.destructured
            runCatching {
                var date = LocalDate.of(today.year, mo.toInt(), d.toInt())
                if (date.isAfter(today)) date = date.minusYears(1)
                return date..date
            }
        }
        Regex("""\bdia (\d{1,2})\b""").find(q)?.let { m ->
            runCatching {
                var date = today.withDayOfMonth(m.groupValues[1].toInt())
                if (date.isAfter(today)) date = date.minusMonths(1)
                return date..date
            }
        }
        when {
            q.contains("anteontem") -> return today.minusDays(2).let { it..it }
            q.contains("ontem") -> return today.minusDays(1).let { it..it }
            q.contains(" hoje") -> return today..today
            q.contains("semana passada") -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1)
                return monday..monday.plusDays(6)
            }
            q.contains("semana") -> return today.minusDays(6)..today
            q.contains(" mes") || q.contains("30 dias") -> return today.minusDays(29)..today
        }
        WEEKDAYS.entries.firstOrNull { q.contains(it.key) }?.let { (_, dow) ->
            val d = today.with(TemporalAdjusters.previousOrSame(dow))
            return d..d
        }
        return null
    }

    private fun words(s: String) = OutputGuard.strip(s).split(Regex("""[^a-z0-9]+""")).filter { it.length >= 4 }.toSet()

    fun retrieve(question: String, docs: List<Doc>, today: LocalDate, budget: Int = DEFAULT_BUDGET): List<Doc> {
        val topics = FactRouter.topics(question).ifEmpty { Metric.values().toSet() }
        val range = dateRange(question, today)
        val q = OutputGuard.strip(question)
        val most = MOST.any { q.contains(it) }
        val least = LEAST.any { q.contains(it) }
        val qWords = words(question)

        val candidates = docs.filter { it.metric in topics }
        // Dias extremos por assunto, para perguntas de "mais/menos"
        val extremes = buildSet {
            candidates.filter { it.kind == DocKind.DAY && it.value != null }.groupBy { it.metric }.values.forEach { list ->
                if (most) add(list.maxBy { it.value!! })
                if (least) add(list.minBy { it.value!! })
            }
        }
        fun overlaps(d: Doc) = range != null && d.from != null && d.to != null && !d.to.isBefore(range.start) && !d.from.isAfter(range.endInclusive)

        val scored = candidates.map { d ->
            var score = 0.0
            if (overlaps(d)) score += if (d.kind == DocKind.DAY) 6 else 4
            if (d in extremes) score += 6
            if (range == null && !most && !least) score += when (d.kind) { DocKind.SUMMARY -> 4.0; DocKind.MONTH -> 3.0; DocKind.WEEK -> 2.0; DocKind.DAY -> 0.0 }
            else score += when (d.kind) { DocKind.SUMMARY -> 1.0; DocKind.MONTH -> 1.5; else -> 0.0 }
            score += (words(d.text) intersect qWords).size * 0.5
            // Mais recente primeiro em caso de empate
            score += (d.to?.let { 30 - java.time.temporal.ChronoUnit.DAYS.between(it, today).coerceIn(0, 30) } ?: 0) / 1000.0
            d to score
        }.sortedByDescending { it.second }
        // Com um alvo claro (data citada ou "mais/menos"), descarta o que só coincide em palavras:
        // menos ruído para um modelo pequeno
        val minScore = if ((scored.firstOrNull()?.second ?: 0.0) >= 4) 1.0 else 0.2
        val relevant = scored.filter { it.second > minScore }

        val picked = mutableListOf<Doc>()
        var used = 0
        for ((d, _) in relevant) {
            if (used + d.text.length > budget) continue
            picked += d
            used += d.text.length + 3
        }
        // Ordem cronológica ajuda o modelo a ler
        return picked.sortedWith(compareBy({ it.metric.ordinal }, { it.from ?: LocalDate.MIN }))
    }
}
