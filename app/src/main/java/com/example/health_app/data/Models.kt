package com.example.health_app.data

import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

// Classe Kotlin para facilitar o uso dos dados de acordo com o estado deles
sealed interface LoadState<out T> {
    object Loading : LoadState<Nothing> // Dados sendo carregados ainda
    object NoPermission : LoadState<Nothing> // Em caso dos dados nao serem acessados
    object Empty : LoadState<Nothing> // Em caso dos dados virem vazios
    data class Data<T>(val value: T) : LoadState<T> // Quando os dados sao capturados
    data class Error(val message: String) : LoadState<Nothing> // Em caso de erro
}

// Chamar essa funcao quando estiver carregando
fun <T> LoadState<T>.valueOrNull(): T? = (this as? LoadState.Data<T>)?.value


data class DailySteps(val date: LocalDate, val steps: Long?) // null = sem registro no dia

data class StepsStats(
    val days: List<DailySteps>,
    val averagePerDay: Double,          // só considera dias com registro
    val busiestWeekday: DayOfWeek,
    val busiestWeekdayAverage: Double
)

data class BpmSample(val time: LocalTime, val bpm: Long)

data class HeartRateStats(
    val samples: List<BpmSample>,       // pontos isolados, ordenados por horário
    val average: Double,
    val min: Long,
    val max: Long
)

data class SleepSession(
    val start: LocalDateTime,           // horário local da sessão
    val end: LocalDateTime,
    val total: Duration,                // sessão completa
    val effective: Duration?            // só sono efetivo, null se não houver estágios
)

data class WeeklySleep(
    val weekStart: LocalDate,           // semana comeca na segunda-feira
    val sessions: Int,
    val avgTotal: Duration,
    val avgEffective: Duration?
)

data class SleepStats(
    val sessions: List<SleepSession>,
    val avgTotal: Duration,
    val avgEffective: Duration?,
    val avgStart: LocalTime,
    val avgEnd: LocalTime,
    val startVariationMinutes: Long,
    val endVariationMinutes: Long,
    val weekly: List<WeeklySleep>
)

data class OxygenReading(
    val percentage: Int,
    val time: LocalDateTime,              // horário local da medição
    val source: String? = null            // pacote do app que gravou o dado no Health Connect
)

data class OxygenStats(
    val readings: List<OxygenReading>,    // mais recente primeiro
    val latest: OxygenReading,
    val average: Double,
    val min: Int,
    val max: Int
)

// Situação do Health Connect e das permissões de leitura
data class AccessState(
    val sdkStatus: Int,
    val granted: Set<String>,
    val required: Set<String>
) {
    val available: Boolean get() = sdkStatus == androidx.health.connect.client.HealthConnectClient.SDK_AVAILABLE
    val grantedCount: Int get() = required.count { it in granted }
    val all: Boolean get() = available && grantedCount == required.size
    val none: Boolean get() = grantedCount == 0
}

data class HealthReport(
    val generatedAt: LocalDateTime,
    val stepsToday: Long?,                // null = sem registro hoje
    val steps7: LoadState<StepsStats>,
    val steps30: LoadState<StepsStats>,
    val heartRate: LoadState<HeartRateStats>, // hoje
    val oxygen: LoadState<OxygenReading>,
    val sleep30: LoadState<SleepStats>,
    val sleep7: SleepStats?               // últimos 7 dias, derivado das mesmas sessões
)