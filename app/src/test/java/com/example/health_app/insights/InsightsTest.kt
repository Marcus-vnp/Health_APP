package com.example.health_app.insights

import com.example.health_app.data.BpmSample
import com.example.health_app.data.DailySteps
import com.example.health_app.data.LoadState
import com.example.health_app.data.StatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class InsightsTest {

    private val today = LocalDate.of(2026, 12, 9)

    private fun steps30(week: List<Long?>, before: Long?): LoadState.Data<com.example.health_app.data.StepsStats> {
        val days = (29 downTo 0).map { i ->
            val d = today.minusDays(i.toLong())
            DailySteps(d, if (i < 7) week[6 - i] else before)
        }
        return LoadState.Data(StatsCalculator.steps(days)!!)
    }

    @Test fun stepsComparesWeekWithPreviousDays() {
        val f = InsightRules.steps(steps30(listOf(12000L, 12000, 12000, 12000, 12000, 12000, 12000), 10000L))
        assertEquals("Média de 12.000 passos por dia nos últimos 7 dias (7 de 7 dias com registro).", f[0].text)
        assertEquals("20% acima da média dos 23 dias anteriores com registro (10.000 passos por dia).", f[1].text)
    }

    @Test fun smallChangeIsDescribedAsSimilar() {
        val f = InsightRules.steps(steps30(List(7) { 10500L }, 10000L))
        assertTrue(f[1].text.startsWith("Semelhante"))
    }

    @Test fun missingDayIsNotCountedAsZero() {
        val f = InsightRules.steps(steps30(listOf(8000L, null, 8000, 8000, 8000, 8000, 8000), 8000L))
        assertTrue(f[0].text.contains("8.000 passos") && f[0].text.contains("6 de 7"))
    }

    @Test fun missingDataProducesHonestFinding() {
        assertEquals("Sem permissão para ler passos.", InsightRules.steps(LoadState.NoPermission)[0].text)
        assertEquals("Sem registros de frequência cardíaca hoje.", InsightRules.heart(LoadState.Empty)[0].text)
    }

    @Test fun heartRateFindingHasNoJudgement() {
        val hr = StatsCalculator.heartRate(listOf(BpmSample(LocalTime.NOON, 60), BpmSample(LocalTime.of(13, 0), 100)))!!
        val text = InsightRules.heart(LoadState.Data(hr))[0].text
        assertEquals("Frequência cardíaca de hoje: média de 80 bpm, mínima de 60 bpm e máxima de 100 bpm, em 2 medições.", text)
    }

    private val facts = listOf(
        Finding(Metric.STEPS, "Média de 10.394 passos por dia nos últimos 7 dias (6 de 7 dias com registro)."),
        Finding(Metric.SLEEP, "Horário médio de dormir 23:33 e de acordar 06:50.")
    )

    @Test fun guardAcceptsTextUsingOnlyKnownNumbers() {
        val r = OutputGuard.check("**Resumo:** Nos últimos 7 dias você deu em média 10.394 passos, em 6 dias com registro, e dormiu por volta das 23:33.", facts)
        assertTrue(r is GuardResult.Ok)
        assertTrue((r as GuardResult.Ok).text.startsWith("Nos últimos"))
    }

    @Test fun guardRejectsInventedNumbers() {
        val r = OutputGuard.check("Você deu 11.000 passos por dia.", facts)
        assertTrue(r is GuardResult.Rejected && r.reason.contains("11000"))
    }

    @Test fun guardRejectsDiagnosisAndJudgement() {
        assertTrue(OutputGuard.check("Seu sono indica insônia.", facts) is GuardResult.Rejected)
        assertTrue(OutputGuard.check("Seus passos estão dentro do normal.", facts) is GuardResult.Rejected)
        assertTrue(OutputGuard.check("Isso pode ser um diagnóstico.", facts) is GuardResult.Rejected)
    }

    @Test fun numberNormalization() {
        assertEquals("10394", OutputGuard.normalizeNumber("10.394"))
        assertEquals("9", OutputGuard.normalizeNumber("09"))
        assertEquals("7,5", OutputGuard.normalizeNumber("7,5"))
    }

    @Test fun promptContainsAllFacts() {
        val p = InsightPrompt.build(facts)
        facts.forEach { assertTrue(p.contains(it.text)) }
        assertTrue(p.trimEnd().endsWith("Resumo:"))
    }

    @Test fun brokenAccentsAreRepaired() {
        val broken = String("parágrafo e frequência".toByteArray(Charsets.UTF_8).map { (it.toInt() and 0xFF).toChar() }.toCharArray())
        assertEquals("parágrafo e frequência", OutputGuard.clean(broken))
        assertEquals("últimos 7 dias", OutputGuard.clean("últimos 7 dias"))
        assertEquals("SpO₂", OutputGuard.clean("SpO₂"))
    }

    @Test fun diseaseQuestionsAreBlockedBeforeTheModel() {
        assertEquals(TopicGuard.Result.Blocked, TopicGuard.check("Isso indica alguma doença?"))
        assertEquals(TopicGuard.Result.Blocked, TopicGuard.check("Meu sono é normal?"))
        assertEquals(TopicGuard.Result.Blocked, TopicGuard.check("Que remédio devo tomar?"))
        assertEquals(TopicGuard.Result.Allowed, TopicGuard.check("Quantos passos dei por dia?"))
        assertEquals(TopicGuard.Result.Allowed, TopicGuard.check("Que horas costumo dormir?"))
    }

    @Test fun numbersFromTheQuestionAreAllowed() {
        val r = OutputGuard.check("Você passou de 8.000 passos em 6 de 7 dias.", facts, extraAllowed = "Passei de 8.000 passos?")
        assertTrue(r is GuardResult.Ok)
    }

    @Test fun chatPromptContainsQuestionAndFacts() {
        val p = ChatPrompt.build(facts, "Como foi meu sono?")
        assertTrue(p.contains("Pergunta: Como foi meu sono?") && p.contains(facts[1].text))
    }

    @Test fun questionsOnlyGetFactsOfTheirTopic() {
        assertEquals(listOf(facts[1]), FactRouter.relevant("Como foi meu sono?", facts))
        assertEquals(listOf(facts[0]), FactRouter.relevant("Qual dia andei mais?", facts))
        assertEquals(facts, FactRouter.relevant("Me conte algo", facts))
    }

    private fun kb(): List<Doc> {
        val days = (29 downTo 0).map { i ->
            val d = today.minusDays(i.toLong())
            DailySteps(d, when (i) { 2 -> 15000L; 4 -> null; else -> 8000L })
        }
        return KnowledgeBase.build(today, emptyList(), LoadState.Data(StatsCalculator.steps(days)!!),
            LoadState.Empty, LoadState.Empty, LoadState.Empty)
    }

    @Test fun ragFindsTheDayAskedFor() {
        val r = Retriever.retrieve("Quantos passos dei ontem?", kb(), today)
        assertTrue(r.any { it.text == "ter, 08/12: 8.000 passos." })
    }

    @Test fun ragFindsTheBestDayInTheWholeMonth() {
        val r = Retriever.retrieve("Qual dia andei mais?", kb(), today)
        assertTrue(r.any { it.text.startsWith("seg, 07/12: 15.000 passos") })
    }

    @Test fun ragUnderstandsDatesAndWeekdays() {
        assertEquals(LocalDate.of(2026, 12, 5)..LocalDate.of(2026, 12, 5), Retriever.dateRange("e no dia 05/12?", today))
        assertEquals(LocalDate.of(2026, 12, 7)..LocalDate.of(2026, 12, 7), Retriever.dateRange("e na segunda?", today))
        assertEquals(LocalDate.of(2026, 11, 30)..LocalDate.of(2026, 12, 6), Retriever.dateRange("e na semana passada?", today))
        val r = Retriever.retrieve("Quantos passos no dia 05/12?", kb(), today)
        assertTrue(r.map { it.text }.toString(), r.any { it.text == "sáb, 05/12: sem registro de passos." })
        assertTrue("só o dia e o resumo do mês: $r", r.size <= 3)
    }

    @Test fun ragRespectsTheBudget() {
        val r = Retriever.retrieve("Me fale dos passos do mês", kb(), today, budget = 300)
        assertTrue(r.sumOf { it.text.length } <= 300)
    }
}
