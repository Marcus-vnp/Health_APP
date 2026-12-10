package com.example.health_app.data

import java.time.LocalDate

/**
 * Fonte alternativa de registros, para testar as telas sem relógio ou sem dados no Health Connect
 * (por exemplo, dados de demonstração num build de debug). Em produção nada é registrado aqui e o
 * app lê só do Health Connect. Cada função devolve null quando não tem dados para oferecer, e aí
 * o Health Connect é usado normalmente.
 */
interface AlternativeHealthSource {
    /** Passos por dia, de [first] até hoje; dia ausente no mapa = sem registro. */
    fun steps(first: LocalDate): Map<LocalDate, Long?>?
    fun heartRate(date: LocalDate): List<BpmSample>?
    /** Sessões que terminam em [firstDay] ou depois. */
    fun sleep(firstDay: LocalDate): List<SleepSession>?
    fun oxygen(firstDay: LocalDate): List<OxygenReading>?
}

object AlternativeSources {
    @Volatile
    var current: AlternativeHealthSource? = null
}
