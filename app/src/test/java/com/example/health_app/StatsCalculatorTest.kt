package com.example.health_app

import com.example.health_app.data.DailySteps
import com.example.health_app.data.OxygenReading
import com.example.health_app.data.SleepSession
import com.example.health_app.data.StatsCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class StatsCalculatorTest {

    private val monday = LocalDate.of(2026, 12, 7)

    @Test
    fun `media de passos ignora dias sem registro`() {
        val days = listOf(
            DailySteps(monday, 1_000),
            DailySteps(monday.plusDays(1), null),     // sem registro
            DailySteps(monday.plusDays(2), 3_000)
        )
        val stats = StatsCalculator.steps(days)!!
        assertEquals(2_000.0, stats.averagePerDay, 0.001)
        assertEquals(3, stats.days.size)
    }

    @Test
    fun `zero registrado entra na media e nao vira ausencia`() {
        val days = listOf(DailySteps(monday, 0), DailySteps(monday.plusDays(1), 4_000))
        val stats = StatsCalculator.steps(days)!!
        assertEquals(2_000.0, stats.averagePerDay, 0.001)
        assertEquals(0L, stats.days.first().steps)
    }

    @Test
    fun `sem nenhum registro devolve null (estado vazio)`() {
        assertNull(StatsCalculator.steps(listOf(DailySteps(monday, null))))
        assertNull(StatsCalculator.heartRate(emptyList()))
        assertNull(StatsCalculator.sleep(emptyList()))
        assertNull(StatsCalculator.oxygen(emptyList()))
    }

    @Test
    fun `dia mais movimentado usa media por dia da semana`() {
        val days = listOf(
            DailySteps(monday, 10_000),
            DailySteps(monday.plusDays(1), 2_000),
            DailySteps(monday.plusDays(7), 6_000)   // outra segunda
        )
        val stats = StatsCalculator.steps(days)!!
        assertEquals(DayOfWeek.MONDAY, stats.busiestWeekday)
        assertEquals(8_000.0, stats.busiestWeekdayAverage, 0.001)
    }

    @Test
    fun `fillDays cria um item por dia e mantem null para dias ausentes`() {
        val filled = StatsCalculator.fillDays(monday, 3, mapOf(monday to 500L, monday.plusDays(2) to 0L))
        assertEquals(listOf(500L, null, 0L), filled.map { it.steps })
        assertEquals(listOf(monday, monday.plusDays(1), monday.plusDays(2)), filled.map { it.date })
    }

    @Test
    fun `horario medio de sono atravessa a meia-noite`() {
        fun session(startH: Int, startM: Int, day: LocalDate) =
            day.atTime(startH, startM).let { SleepSession(it, it.plusHours(7), Duration.ofHours(7), null) }
        val stats = StatsCalculator.sleep(listOf(
            session(23, 30, monday),
            session(0, 30, monday.plusDays(2))
        ))!!
        assertEquals(LocalTime.of(0, 0), stats.avgStart)
        assertNull(stats.avgEffective) // sem estágios: não inventa sono efetivo
    }

    @Test
    fun `oxigenacao ordena da mais recente e calcula media`() {
        val r1 = OxygenReading(95, LocalDateTime.of(2026, 12, 8, 8, 0))
        val r2 = OxygenReading(99, LocalDateTime.of(2026, 12, 9, 8, 0))
        val stats = StatsCalculator.oxygen(listOf(r1, r2))!!
        assertEquals(r2, stats.latest)
        assertEquals(97.0, stats.average, 0.001)
        assertEquals(95, stats.min)
    }
}
