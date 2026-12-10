package com.example.health_app.ui

import android.content.Context
import com.example.health_app.R
import java.text.NumberFormat
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

// Formatação local (pt-BR quando o aparelho estiver em português)
object Format {
    private val locale: Locale get() = Locale.getDefault()

    fun number(v: Number): String = NumberFormat.getIntegerInstance(locale).format(v)
    fun number(v: Double): String = NumberFormat.getIntegerInstance(locale).format(v.roundToInt())

    fun time(t: LocalTime): String = t.format(DateTimeFormatter.ofPattern("HH:mm", locale))
    fun time(t: LocalDateTime): String = time(t.toLocalTime())

    /** 09/12 */
    fun dayMonth(d: LocalDate): String = d.format(DateTimeFormatter.ofPattern("dd/MM", locale))

    /** qua, 09/12 */
    fun weekdayDayMonth(d: LocalDate): String =
        "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, locale).trimEnd('.')}, ${dayMonth(d)}"

    /** 09/12 23:20 */
    fun dateTime(t: LocalDateTime): String = "${dayMonth(t.toLocalDate())} ${time(t)}"

    /** quarta-feira, 9 de dezembro de 2026 (minúscula, para usar no meio da frase) */
    fun longDateInline(d: LocalDate): String =
        d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))

    /** Quarta-feira, 9 de dezembro de 2026 (início de frase) */
    fun longDate(d: LocalDate): String = longDateInline(d).replaceFirstChar { it.uppercase(locale) }

    fun weekdayName(d: java.time.DayOfWeek): String = d.getDisplayName(TextStyle.FULL, locale)

    /** 7h 05min */
    fun duration(ctx: Context, d: Duration): String {
        val h = d.toHours().toInt()
        val m = (d.toMinutes() % 60).toInt()
        return if (h == 0) ctx.getString(R.string.duration_m, m) else ctx.getString(R.string.duration_hm, h, m)
    }

    /** Versão falada para o TalkBack: "7 horas e 5 minutos" */
    fun durationSpoken(ctx: Context, d: Duration): String =
        ctx.getString(R.string.duration_hm_spoken, d.toHours().toInt(), (d.toMinutes() % 60).toInt())

    fun hours(d: Duration): Double = d.toMinutes() / 60.0
}

/** Formato usado pelo relatório PDF (mantido igual ao original: "7h 5min"). */
fun formatDuration(d: Duration): String = "${d.toHours()}h ${d.toMinutes() % 60}min"
