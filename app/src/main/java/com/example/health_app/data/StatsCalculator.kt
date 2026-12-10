package com.example.health_app.data

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object StatsCalculator {

    fun steps(days: List<DailySteps>): StepsStats? {
        val withData = days.mapNotNull { d -> d.steps?.let { d.date to it } }
        if (withData.isEmpty()) return null

        val byWeekday = withData
            .groupBy({ it.first.dayOfWeek }, { it.second })
            .mapValues { it.value.average() }
        val best = byWeekday.maxByOrNull { it.value }!!

        return StepsStats(
            days = days,
            averagePerDay = withData.map { it.second }.average(),
            busiestWeekday = best.key,
            busiestWeekdayAverage = best.value
        )
    }

    // Garante um item por dia no período, mesmo quando o Health Connect não devolve o dia.
    // Dia ausente = null (sem registro); 0 registrado continua 0.
    fun fillDays(first: java.time.LocalDate, days: Int, values: Map<java.time.LocalDate, Long?>): List<DailySteps> =
        (0 until days).map { i ->
            val d = first.plusDays(i.toLong())
            DailySteps(d, values[d])
        }

    fun oxygen(readings: List<OxygenReading>): OxygenStats? {
        if (readings.isEmpty()) return null
        val sorted = readings.sortedByDescending { it.time }
        val values = sorted.map { it.percentage }
        return OxygenStats(sorted, sorted.first(), values.average(), values.min(), values.max())
    }

    fun heartRate(samples: List<BpmSample>): HeartRateStats? {
        if (samples.isEmpty()) return null
        val values = samples.map { it.bpm }
        return HeartRateStats(samples, values.average(), values.min(), values.max())
    }

    fun sleep(sessions: List<SleepSession>): SleepStats? {
        if (sessions.isEmpty()) return null

        val starts = sessions.map { it.start.toLocalTime().toMinuteOfDay() }
        val ends = sessions.map { it.end.toLocalTime().toMinuteOfDay() }
        val avgStart = circularMean(starts)
        val avgEnd = circularMean(ends)

        val weekly = sessions
            .groupBy { it.end.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
            .entries
            .sortedBy { it.key }
            .map { (weekStart, list) ->
                WeeklySleep(weekStart, list.size, avgTotal(list), avgEffective(list))
            }

        return SleepStats(
            sessions = sessions.sortedBy { it.start },
            avgTotal = avgTotal(sessions),
            avgEffective = avgEffective(sessions),
            avgStart = avgStart.toLocalTime(),
            avgEnd = avgEnd.toLocalTime(),
            startVariationMinutes = circularStdDev(starts, avgStart).roundToInt().toLong(),
            endVariationMinutes = circularStdDev(ends, avgEnd).roundToInt().toLong(),
            weekly = weekly
        )
    }

    private fun avgTotal(list: List<SleepSession>): Duration =
        Duration.ofSeconds(list.map { it.total.seconds }.average().toLong())

    // Filtragem do sono
    private fun avgEffective(list: List<SleepSession>): Duration? {
        val values = list.mapNotNull { it.effective?.seconds }
        return if (values.isEmpty()) null else Duration.ofSeconds(values.average().toLong())
    }

    private fun LocalTime.toMinuteOfDay() = hour * 60 + minute

    private fun Double.toLocalTime(): LocalTime {
        val m = roundToInt().mod(1440)
        return LocalTime.of(m / 60, m % 60)
    }

    // 23:30 e 00:30
    private fun circularMean(minutes: List<Int>): Double {
        val angles = minutes.map { it / 1440.0 * 2 * PI }
        val mean = atan2(angles.sumOf { sin(it) }, angles.sumOf { cos(it) })
        val positive = if (mean < 0) mean + 2 * PI else mean
        return positive / (2 * PI) * 1440
    }

    private fun circularStdDev(minutes: List<Int>, mean: Double): Double {
        val diffs = minutes.map {
            var d = it - mean
            if (d > 720) d -= 1440
            if (d < -720) d += 1440
            d
        }
        return sqrt(diffs.sumOf { it * it } / diffs.size)
    }
}
