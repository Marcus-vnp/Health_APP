package com.example.health_app.data

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Period
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

// Responsavel por toda conexao com Health Connection
class HealthRepository(context: Context) {

    private val appContext = context.applicationContext
    private val client by lazy { HealthConnectClient.getOrCreate(appContext) }
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val stepsPermission = HealthPermission.getReadPermission(StepsRecord::class)
    private val heartRatePermission = HealthPermission.getReadPermission(HeartRateRecord::class)
    private val sleepPermission = HealthPermission.getReadPermission(SleepSessionRecord::class)
    private val oxygenPermission = HealthPermission.getReadPermission(OxygenSaturationRecord::class)

    companion object {
        val REQUIRED: Set<String> get() = com.example.health_app.HealthConfig.REQUIRED_PERMISSIONS
        val STEPS = HealthPermission.getReadPermission(StepsRecord::class)
        val HEART_RATE = HealthPermission.getReadPermission(HeartRateRecord::class)
        val SLEEP = HealthPermission.getReadPermission(SleepSessionRecord::class)
        val OXYGEN = HealthPermission.getReadPermission(OxygenSaturationRecord::class)
    }

    // Média de BPM pelo proprio Helath Connection
    private val alt: AlternativeHealthSource? get() = AlternativeSources.current

    private fun <T> wrap(value: T?): LoadState<T> = if (value == null) LoadState.Empty else LoadState.Data(value)

    suspend fun loadAverageBpmToday(): LoadState<Long> {
        alt?.heartRate(LocalDate.now())?.let { s -> return wrap(StatsCalculator.heartRate(s)?.average?.roundToInt()?.toLong()) }
        return loadAverageBpmTodayHc()
    }

    private suspend fun loadAverageBpmTodayHc(): LoadState<Long> = load(heartRatePermission) {
        val start = LocalDate.now().atStartOfDay(zone).toInstant()
        client.aggregate(
            AggregateRequest(
                setOf(HeartRateRecord.BPM_AVG),
                TimeRangeFilter.between(start, Instant.now())
            )
        )[HeartRateRecord.BPM_AVG]
    }

    // Passos de hoje. Sem registro -> Empty (não vira 0); 0 registrado continua 0.
    suspend fun loadStepsToday(): LoadState<Long> {
        val today = LocalDate.now()
        alt?.steps(today)?.let { return wrap(it[today]) }
        return loadStepsTodayHc()
    }

    private suspend fun loadStepsTodayHc(): LoadState<Long> = load(stepsPermission) {
        val start = LocalDate.now().atStartOfDay(zone).toInstant()
        client.aggregate(
            AggregateRequest(
                setOf(StepsRecord.COUNT_TOTAL),
                TimeRangeFilter.between(start, Instant.now())
            )
        )[StepsRecord.COUNT_TOTAL]
    }

    fun accessState(granted: Set<String>): AccessState =
        AccessState(HealthConnectClient.getSdkStatus(appContext), granted, REQUIRED)

    // Estado atual do Health Connect e das permissões (nunca lança exceção)
    suspend fun loadAccess(): AccessState {
        val status = HealthConnectClient.getSdkStatus(appContext)
        if (status != HealthConnectClient.SDK_AVAILABLE) return AccessState(status, emptySet(), REQUIRED)
        val granted = try {
            client.permissionController.getGrantedPermissions()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptySet()
        }
        return AccessState(status, granted, REQUIRED)
    }

    suspend fun loadSteps(days: Int): LoadState<StepsStats> {
        val first = LocalDate.now().minusDays(days - 1L)
        alt?.steps(first)?.let { return wrap(StatsCalculator.steps(StatsCalculator.fillDays(first, days, it))) }
        return loadStepsHc(days)
    }

    private suspend fun loadStepsHc(days: Int): LoadState<StepsStats> = load(stepsPermission) {
        val firstDay = LocalDate.now().minusDays(days - 1L)
        val start = firstDay.atStartOfDay()
        val buckets = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = TimeRangeFilter.between(start, LocalDateTime.now()),
                timeRangeSlicer = Period.ofDays(1)
            )
        )
        val byDay = buckets.associate { it.startTime.toLocalDate() to it.result[StepsRecord.COUNT_TOTAL] }
        StatsCalculator.steps(StatsCalculator.fillDays(firstDay, days, byDay))
    }

    suspend fun loadHeartRate(date: LocalDate = LocalDate.now()): LoadState<HeartRateStats> {
        alt?.heartRate(date)?.let { return wrap(StatsCalculator.heartRate(it.sortedBy { s -> s.time })) }
        return loadHeartRateHc(date)
    }

    private suspend fun loadHeartRateHc(date: LocalDate): LoadState<HeartRateStats> =
        load(heartRatePermission) {
            val start = date.atStartOfDay(zone).toInstant()
            val end = date.plusDays(1).atStartOfDay(zone).toInstant()
            val samples = readAll<HeartRateRecord>(TimeRangeFilter.between(start, end))
                .flatMap { it.samples }
                .filter { it.time >= start && it.time < end }
                .sortedBy { it.time }
                .map { BpmSample(it.time.atZone(zone).toLocalTime(), it.beatsPerMinute) }
            StatsCalculator.heartRate(samples)
        }

    suspend fun loadSleep(days: Int): LoadState<SleepStats> {
        alt?.sleep(LocalDate.now().minusDays(days - 1L))?.let { return wrap(StatsCalculator.sleep(it.sortedBy { s -> s.start })) }
        return loadSleepHc(days)
    }

    private suspend fun loadSleepHc(days: Int): LoadState<SleepStats> = load(sleepPermission) {
        val firstDay = LocalDate.now().minusDays(days - 1L)
        val start = firstDay.atStartOfDay(zone).toInstant()
        val sessions = readAll<SleepSessionRecord>(TimeRangeFilter.between(start, Instant.now()))
            .map { it.toSession() }
            .filter { !it.end.toLocalDate().isBefore(firstDay) }
        StatsCalculator.sleep(sessions)
    }

    suspend fun loadLatestOxygen(): LoadState<OxygenReading> {
        alt?.oxygen(LocalDate.now().minusDays(7))?.let { r -> return wrap(r.maxByOrNull { it.time }) }
        return loadLatestOxygenHc()
    }

    private suspend fun loadLatestOxygenHc(): LoadState<OxygenReading> = load(oxygenPermission) {
        val now = Instant.now()
        val record = client.readRecords(
            ReadRecordsRequest(
                recordType = OxygenSaturationRecord::class,
                timeRangeFilter = TimeRangeFilter.between(now.minus(7, ChronoUnit.DAYS), now),
                ascendingOrder = false,
                pageSize = 1
            )
        ).records.firstOrNull()
        record?.toReading()
    }

    // Todas as medições de SpO2 dos últimos [days] dias (hoje incluso)
    suspend fun loadOxygen(days: Int): LoadState<OxygenStats> {
        alt?.oxygen(LocalDate.now().minusDays(days - 1L))?.let { return wrap(StatsCalculator.oxygen(it)) }
        return loadOxygenHc(days)
    }

    private suspend fun loadOxygenHc(days: Int): LoadState<OxygenStats> = load(oxygenPermission) {
        val start = LocalDate.now().minusDays(days - 1L).atStartOfDay(zone).toInstant()
        val readings = readAll<OxygenSaturationRecord>(TimeRangeFilter.between(start, Instant.now()))
            .map { it.toReading() }
        StatsCalculator.oxygen(readings)
    }

    private fun OxygenSaturationRecord.toReading() = OxygenReading(
        percentage.value.roundToInt(),
        time.atZone(zone).toLocalDateTime(),
        metadata.dataOrigin.packageName.ifBlank { null }
    )

    // Verificacao de permissoes
    private suspend fun <T> load(permission: String, block: suspend () -> T?): LoadState<T> {
        if (HealthConnectClient.getSdkStatus(appContext) != HealthConnectClient.SDK_AVAILABLE) {
            return LoadState.Error("Health Connect indisponível neste dispositivo.")
        }
        return try {
            val granted = client.permissionController.getGrantedPermissions()
            if (permission !in granted) {
                LoadState.NoPermission
            } else {
                val result = block()
                if (result == null) LoadState.Empty else LoadState.Data(result)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            LoadState.NoPermission
        } catch (e: Exception) {
            LoadState.Error(e.message ?: "Erro ao ler dados do Health Connect.")
        }
    }

    private suspend inline fun <reified T : Record> readAll(filter: TimeRangeFilter): List<T> {
        val result = mutableListOf<T>()
        var token: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(recordType = T::class, timeRangeFilter = filter, pageToken = token)
            )
            result += response.records
            token = response.pageToken
        } while (token != null)
        return result
    }

    private fun SleepSessionRecord.toSession(): SleepSession {
        // Usa o fuso gravado no registro (ou o do aparelho); a sessão pode cruzar a meia-noite
        val startLocal = LocalDateTime.ofInstant(startTime, startZoneOffset ?: zone)
        val endLocal = LocalDateTime.ofInstant(endTime, endZoneOffset ?: zone)

        val sleepTypes = setOf(
            SleepSessionRecord.STAGE_TYPE_SLEEPING,
            SleepSessionRecord.STAGE_TYPE_LIGHT,
            SleepSessionRecord.STAGE_TYPE_DEEP,
            SleepSessionRecord.STAGE_TYPE_REM
        )
        val effective = if (stages.isEmpty()) null else stages
            .filter { it.stage in sleepTypes }
            .fold(Duration.ZERO) { acc, s -> acc.plus(Duration.between(s.startTime, s.endTime)) }

        return SleepSession(startLocal, endLocal, Duration.between(startTime, endTime), effective)
    }

    suspend fun loadReport(): HealthReport {
        val steps30 = loadSteps(30)
        val sleep30 = loadSleep(30)
        val firstDay7 = LocalDate.now().minusDays(6)

        return HealthReport(
            generatedAt = LocalDateTime.now(),
            stepsToday = steps30.valueOrNull()?.days?.lastOrNull()?.steps,
            steps7 = steps30.derive { StatsCalculator.steps(it.days.takeLast(7)) },
            steps30 = steps30,
            heartRate = loadHeartRate(),
            oxygen = loadLatestOxygen(),
            sleep30 = sleep30,
            sleep7 = sleep30.valueOrNull()?.let { stats ->
                StatsCalculator.sleep(stats.sessions.filter { !it.end.toLocalDate().isBefore(firstDay7) })
            }
        )
    }

    private fun <T, R> LoadState<T>.derive(transform: (T) -> R?): LoadState<R> = when (this) {
        is LoadState.Data -> transform(value)?.let { LoadState.Data(it) } ?: LoadState.Empty
        LoadState.Loading -> LoadState.Loading
        LoadState.Empty -> LoadState.Empty
        LoadState.NoPermission -> LoadState.NoPermission
        is LoadState.Error -> this
    }

}
