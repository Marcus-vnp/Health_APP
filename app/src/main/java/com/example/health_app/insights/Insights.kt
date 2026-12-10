package com.example.health_app.insights

import com.example.health_app.data.HeartRateStats
import com.example.health_app.data.LoadState
import com.example.health_app.data.OxygenStats
import com.example.health_app.data.SleepStats
import com.example.health_app.data.StepsStats
import java.text.NumberFormat
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Metric { STEPS, SLEEP, HEART_RATE, OXYGEN }

/** Um fato calculado pelo app, sem IA. É a única informação que o modelo recebe. */
data class Finding(val metric: Metric, val text: String)

data class InsightInput(
    val today: LocalDate,
    val steps30: LoadState<StepsStats>,      // 30 dias; os 7 últimos são a "semana"
    val sleep7: LoadState<SleepStats>,
    val heartToday: LoadState<HeartRateStats>,
    val oxygen7: LoadState<OxygenStats>
)

/**
 * Regras determinísticas: comparam a pessoa com ela mesma (semana × período anterior)
 * e descrevem o que existe. Não classificam valores como bons ou ruins e não usam
 * faixas de referência clínicas.
 */
object InsightRules {

    /** Diferença mínima, em %, para dizer que a semana ficou acima ou abaixo do período anterior. */
    const val CHANGE_THRESHOLD = 10

    private val locale = Locale.forLanguageTag("pt-BR")
    private fun n(v: Number) = NumberFormat.getIntegerInstance(locale).format(v)
    private fun n(v: Double) = n(v.roundToInt())
    private fun day(d: LocalDate) =
        "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).trimEnd('.')}, ${d.format(DateTimeFormatter.ofPattern("dd/MM"))}"
    private fun weekday(d: DayOfWeek) = d.getDisplayName(TextStyle.FULL, locale)
    private fun time(t: LocalTime) = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    fun duration(d: Duration): String {
        val h = d.toHours(); val m = d.toMinutes() % 60
        return if (h == 0L) "${m}min" else String.format(Locale.ROOT, "%dh %02dmin", h, m)
    }

    fun build(input: InsightInput): List<Finding> =
        steps(input.steps30) + sleep(input.sleep7) + heart(input.heartToday) + oxygen(input.oxygen7)

    private fun missing(metric: Metric, name: String, state: LoadState<*>, period: String): List<Finding> = listOf(
        Finding(metric, when (state) {
            LoadState.NoPermission -> "Sem permissão para ler $name."
            is LoadState.Error -> "Não foi possível ler $name agora."
            else -> "Sem registros de $name $period."
        })
    )

    fun steps(state: LoadState<StepsStats>): List<Finding> {
        val stats = (state as? LoadState.Data)?.value ?: return missing(Metric.STEPS, "passos", state, "nos últimos 7 dias")
        val week = stats.days.takeLast(7)
        val weekValues = week.mapNotNull { it.steps }
        if (weekValues.isEmpty()) return missing(Metric.STEPS, "passos", LoadState.Empty, "nos últimos 7 dias")

        val out = mutableListOf<Finding>()
        val avgWeek = weekValues.average()
        out += Finding(Metric.STEPS, "Média de ${n(avgWeek)} passos por dia nos últimos 7 dias (${weekValues.size} de 7 dias com registro).")

        val before = stats.days.dropLast(7).mapNotNull { it.steps }
        if (before.size >= 7) {
            val avgBefore = before.average()
            if (avgBefore > 0) {
                val pct = ((avgWeek - avgBefore) / avgBefore * 100).roundToInt()
                out += Finding(Metric.STEPS,
                    if (abs(pct) < CHANGE_THRESHOLD) "Semelhante à média dos ${before.size} dias anteriores com registro (${n(avgBefore)} passos por dia)."
                    else "${abs(pct)}% ${if (pct > 0) "acima" else "abaixo"} da média dos ${before.size} dias anteriores com registro (${n(avgBefore)} passos por dia).")
            }
        }
        week.filter { it.steps != null }.maxByOrNull { it.steps!! }?.let {
            out += Finding(Metric.STEPS, "Dia com mais passos na semana: ${day(it.date)}, com ${n(it.steps!!)} passos.")
        }
        if (stats.days.count { it.steps != null } >= 14) {
            out += Finding(Metric.STEPS, "Nos últimos 30 dias, ${weekday(stats.busiestWeekday)} foi o dia mais movimentado (média de ${n(stats.busiestWeekdayAverage)} passos).")
        }
        return out
    }

    fun sleep(state: LoadState<SleepStats>): List<Finding> {
        val s = (state as? LoadState.Data)?.value ?: return missing(Metric.SLEEP, "sono", state, "nos últimos 7 dias")
        val out = mutableListOf<Finding>()
        val effective = s.avgEffective?.let { ", com sono efetivo médio de ${duration(it)}" } ?: ""
        out += Finding(Metric.SLEEP, "${s.sessions.size} noites com registro de sono nos últimos 7 dias; duração média da sessão de ${duration(s.avgTotal)}$effective.")
        out += Finding(Metric.SLEEP, "Horário médio de dormir ${time(s.avgStart)} e de acordar ${time(s.avgEnd)}; o horário de dormir variou cerca de ${s.startVariationMinutes} minutos.")
        if (s.sessions.size >= 2) {
            val shortest = s.sessions.minBy { it.total }
            val longest = s.sessions.maxBy { it.total }
            out += Finding(Metric.SLEEP, "Noite mais curta: ${day(shortest.start.toLocalDate())}, ${duration(shortest.total)}. Mais longa: ${day(longest.start.toLocalDate())}, ${duration(longest.total)}.")
        }
        return out
    }

    fun heart(state: LoadState<HeartRateStats>): List<Finding> {
        val h = (state as? LoadState.Data)?.value ?: return missing(Metric.HEART_RATE, "frequência cardíaca", state, "hoje")
        return listOf(Finding(Metric.HEART_RATE,
            "Frequência cardíaca de hoje: média de ${n(h.average)} bpm, mínima de ${h.min} bpm e máxima de ${h.max} bpm, em ${h.samples.size} medições."))
    }

    fun oxygen(state: LoadState<OxygenStats>): List<Finding> {
        val o = (state as? LoadState.Data)?.value ?: return missing(Metric.OXYGEN, "SpO₂", state, "nos últimos 7 dias")
        return listOf(Finding(Metric.OXYGEN,
            "SpO₂: última medição de ${o.latest.percentage}% em ${day(o.latest.time.toLocalDate())}; menor valor dos últimos 7 dias ${o.min}%, em ${o.readings.size} medições."))
    }
}

/** Texto enviado ao modelo. Curto de propósito: modelos de 1B seguem melhor poucas regras claras. */
object InsightPrompt {
    /** Regras que nenhum prompt importado pode remover (o OutputGuard confere de novo a resposta). */
    val MANDATORY_RULES = listOf(
        "- Use apenas os fatos abaixo. Não invente números, datas nem informações.",
        "- Não faça diagnóstico, não cite doenças, não diga se um valor é normal, bom ou ruim e não recomende remédios ou tratamentos."
    )

    fun build(findings: List<Finding>): String = buildString {
        appendLine("Você escreve resumos curtos para um app de acompanhamento de saúde.")
        appendLine("Regras:")
        appendLine(MANDATORY_RULES[0])
        appendLine("- Copie os números exatamente como estão escritos nos fatos.")
        appendLine(MANDATORY_RULES[1])
        appendLine("- Quando faltar dado, diga só que não há registro.")
        appendLine("- Escreva em português do Brasil, falando com a pessoa (\"você\"), em tom neutro e gentil.")
        appendLine("- No máximo 4 frases, em um único parágrafo, sem listas e sem títulos.")
        appendLine()
        appendLine("Fatos:")
        findings.forEach { appendLine("- ${it.text}") }
        appendLine()
        append("Resumo:")
    }
}

/**
 * Prompt de resumo que vem com o modelo (prompt.txt do pacote, o mesmo usado no treino).
 * Só é usado se tiver o marcador {fatos} (ou {{fatos}}, {facts}); os fatos continuam sendo os
 * calculados pelo app. Regras obrigatórias ausentes no texto importado são acrescentadas no início,
 * então o prompt importado nunca desativa as restrições do app. O OutputGuard confere a resposta
 * de qualquer forma.
 */
object PromptTemplate {
    const val MAX_LENGTH = 4000
    private val FACTS = Regex("""\{\{?\s*(fatos|facts)\s*\}\}?""")

    fun isUsable(template: String?): Boolean =
        template != null && template.length <= MAX_LENGTH && FACTS.containsMatchIn(template)

    private fun normalize(s: String) = OutputGuard.strip(s).replace(Regex("""\s+"""), " ").trim()

    fun render(template: String, findings: List<Finding>): String {
        val facts = findings.joinToString("\n") { "- ${it.text}" }
        val body = FACTS.replace(template.trim()) { facts }
        val plain = normalize(body)
        val missing = InsightPrompt.MANDATORY_RULES.filter { normalize(it) !in plain }
        return if (missing.isEmpty()) body
        else "Regras obrigatórias:\n" + missing.joinToString("\n") + "\n\n" + body
    }

    /** Resumo com o prompt do modelo, se houver um utilizável; senão, o padrão do app. */
    fun summary(template: String?, findings: List<Finding>): String =
        if (template != null && isUsable(template)) render(template, findings) else InsightPrompt.build(findings)
}

/**
 * Resposta montada pelo app, sem IA, com os registros encontrados pelo RAG. Usada quando o modelo
 * ativo não declara suporte a perguntas livres (ex.: especializado em resumos): copiar os registros
 * é mais confiável do que um texto gerado.
 */
object RecordAnswer {
    const val MAX_RECORDS = 4

    fun build(docs: List<String>): String =
        if (docs.isEmpty()) ChatPrompt.NO_DATA
        else "Encontrei isto nos seus registros:\n" + docs.take(MAX_RECORDS).joinToString("\n") { "• $it" }
}

/** Pergunta livre no chat. Sem histórico: cada pergunta recebe só os fatos (cabe no contexto de um modelo pequeno). */
object ChatPrompt {
    const val NO_DATA = "Não tenho esse dado nos seus registros."

    fun build(findings: List<Finding>, question: String): String = buildString {
        appendLine("Você é o assistente de um app de acompanhamento de saúde. Responda à pergunta usando apenas os registros abaixo.")
        appendLine("Regras:")
        appendLine("- Use só os registros. Não invente números, datas nem informações; copie os números e as datas como estão escritos.")
        appendLine("- Se os registros não responderem à pergunta, responda apenas: \"$NO_DATA\"")
        appendLine("- Não faça diagnóstico, não cite doenças, não diga se um valor é normal, bom ou ruim e não recomende remédios ou tratamentos.")
        appendLine("- Escreva em português do Brasil, falando com a pessoa (\"você\"), em tom neutro e gentil, em no máximo 3 frases, sem listas.")
        appendLine()
        appendLine("Registros:")
        findings.forEach { appendLine("- ${it.text}") }
        appendLine()
        appendLine("Pergunta: ${question.trim()}")
        append("Resposta:")
    }
}

/**
 * Escolhe os fatos do assunto da pergunta. Modelos pequenos confundem assuntos quando recebem
 * tudo (ex.: usar a data de uma noite de sono como "dia com mais passos"); com menos fatos, a
 * resposta e a conferência ficam mais confiáveis. Sem assunto reconhecido, vão todos os fatos.
 */
object FactRouter {
    private val KEYWORDS = mapOf(
        Metric.STEPS to listOf("passo", "andei", "andar", "caminh", "movimentad", "atividade", "ativo", "ativa"),
        Metric.SLEEP to listOf("sono", "dorm", "acord", "noite", "deitei", "cama"),
        Metric.HEART_RATE to listOf("frequencia", "cardiac", "coracao", "batimento", "bpm", "pulso"),
        Metric.OXYGEN to listOf("spo", "oxig", "saturac")
    )

    fun topics(question: String): Set<Metric> {
        val plain = OutputGuard.strip(question)
        return KEYWORDS.filter { (_, words) -> words.any { plain.contains(it) } }.keys
    }

    fun relevant(question: String, findings: List<Finding>): List<Finding> {
        val t = topics(question)
        return if (t.isEmpty()) findings else findings.filter { it.metric in t }
    }
}

/**
 * Filtro da pergunta, antes de chegar ao modelo: assuntos de doença, diagnóstico, sintomas
 * ou remédios recebem uma resposta fixa, escrita por pessoas, e não vão para a IA.
 */
object TopicGuard {
    const val MAX_QUESTION = 300

    private val BLOCKED = listOf(
        "doen", "diagnost", "sintoma", "remedio", "medicament", "tratament", "cancer", "tumor", "diabet",
        "hipertens", "pressao", "infart", "avc", "derrame", "covid", "gripe", "febre", "apneia", "insonia",
        "arritmi", "taquicardi", "bradicardi", "depress", "ansiedad", "dor ", "dores", "doi ", "gravid",
        "normal", "grave", "perigo", "preocup", "morrer", "morte", "urgenc", "emergenc", "suplement", "dieta"
    )

    sealed interface Result {
        object Allowed : Result
        object Blocked : Result
        object TooLong : Result
    }

    fun check(question: String): Result {
        if (question.length > MAX_QUESTION) return Result.TooLong
        val plain = " " + OutputGuard.strip(question) + " "
        return if (BLOCKED.any { plain.contains(it) }) Result.Blocked else Result.Allowed
    }
}

sealed interface GuardResult {
    data class Ok(val text: String) : GuardResult
    data class Rejected(val reason: String) : GuardResult
}

/**
 * Confere o texto do modelo antes de mostrar: só passa se todos os números vierem dos fatos
 * e se não houver termos de diagnóstico ou julgamento. Se reprovar, a tela mostra o motivo.
 */
object OutputGuard {

    const val MAX_LENGTH = 900

    /** Radicais sem acento; casam com variações ("diagnóstico", "diagnosticar"...). */
    private val FORBIDDEN = listOf(
        "diagnost", "doenca", "apneia", "insonia", "arritmi", "taquicardi", "bradicardi", "hipox",
        "hipertens", "diabet", "depress", "remedio", "medicament", "tratament", "normal", "saudave",
        "preocupa", "perigo", "grave", "urgen", "emergenc", "voce tem ", "voce sofre"
    )

    private val NUMBER = Regex("""\d+(?:[.,]\d+)*""")

    fun strip(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    /** "10.394" → "10394"; "09" → "9"; "7,5" fica "7,5". */
    fun normalizeNumber(raw: String): String {
        val noThousands = if (Regex("""\d{1,3}(\.\d{3})+""").matches(raw)) raw.replace(".", "") else raw
        return noThousands.split('.', ',').joinToString(",") { it.trimStart('0').ifEmpty { "0" } }
    }

    fun numbersIn(text: String): Set<String> = NUMBER.findAll(text).map { normalizeNumber(it.value) }.toSet()

    /**
     * Conserta acentos quebrados: o motor às vezes entrega os bytes UTF-8 de um caractere
     * como caracteres soltos ("parÃ¡grafo" em vez de "parágrafo"). Junta de volta só as
     * sequências que formam UTF-8 válido; o resto fica como está.
     */
    fun fixEncoding(s: String): String {
        if (s.none { it.code in 0x80..0xFF }) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i].code
            val len = when (c) { in 0xC2..0xDF -> 2; in 0xE0..0xEF -> 3; in 0xF0..0xF4 -> 4; else -> 0 }
            if (len > 0 && i + len <= s.length && (1 until len).all { s[i + it].code in 0x80..0xBF }) {
                val bytes = ByteArray(len) { s[i + it].code.toByte() }
                val decoded = String(bytes, Charsets.UTF_8)
                if (!decoded.contains('\uFFFD')) {
                    out.append(decoded)
                    i += len
                    continue
                }
            }
            out.append(s[i])
            i++
        }
        return out.toString()
    }

    fun clean(raw: String): String = fixEncoding(raw)
        .replace(Regex("""<[^>]*>"""), "")          // tokens de controle que escaparem
        .replace(Regex("""[*#_`]"""), "")            // markdown
        .replace(Regex("""^\s*resumo:\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** [extraAllowed]: texto cujos números também podem aparecer (por exemplo, a pergunta da pessoa). */
    fun check(raw: String, findings: List<Finding>, extraAllowed: String = ""): GuardResult {
        val text = clean(raw)
        if (text.isBlank()) return GuardResult.Rejected("o modelo não gerou texto")
        if (text.length > MAX_LENGTH) return GuardResult.Rejected("o texto passou do tamanho máximo")

        val plain = strip(text)
        FORBIDDEN.firstOrNull { plain.contains(it) }?.let {
            return GuardResult.Rejected("usou um termo de diagnóstico ou julgamento (\"${it.trim()}\")")
        }
        val allowed = findings.flatMap { numbersIn(it.text) }.toSet() + numbersIn(extraAllowed)
        val unknown = numbersIn(text) - allowed
        if (unknown.isNotEmpty()) {
            return GuardResult.Rejected("citou ${if (unknown.size == 1) "um número que não está" else "números que não estão"} nos fatos (${unknown.take(3).joinToString(", ")})")
        }
        return GuardResult.Ok(text)
    }
}
