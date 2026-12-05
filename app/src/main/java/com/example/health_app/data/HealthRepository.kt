package com.example.health_app.data

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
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

// Responsavel por toda conexao com Health Connection
class HealthRepository(context: Context) {

    private val appContext = context.applicationContext
    private val client by lazy { HealthConnectClient.getOrCreate(appContext) }
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val stepsPermission = HealthPermission.getReadPermission(StepsRecord::class)
    private val heartRatePermission = HealthPermission.getReadPermission(HeartRateRecord::class)
    private val sleepPermission = HealthPermission.getReadPermission(SleepSessionRecord::class)

    // Média de BPM pelo proprio Helath Connection
    suspend fun loadAverageBpmToday(): LoadState<Long> = load(heartRatePermission) {
        val start = LocalDate.now().atStartOfDay(zone).toInstant()
        client.aggregate(
            AggregateRequest(
                setOf(HeartRateRecord.BPM_AVG),
                TimeRangeFilter.between(start, Instant.now())
            )
        )[HeartRateRecord.BPM_AVG]
    }

    suspend fun loadSteps(days: Int): LoadState<StepsStats> = load(stepsPermission) {
        val start = LocalDate.now().minusDays(days - 1L).atStartOfDay()
        val buckets = client.aggregateGroupByPeriod(
            AggregateGroupByPeriodRequest(
                metrics = setOf(StepsRecord.COUNT_TOTAL),
                timeRangeFilter = TimeRangeFilter.between(start, LocalDateTime.now()),
                timeRangeSlicer = Period.ofDays(1)
            )
        )
        val daily = buckets.map {
            DailySteps(it.startTime.toLocalDate(), it.result[StepsRecord.COUNT_TOTAL])
        }
        StatsCalculator.steps(daily)
    }

    suspend fun loadHeartRate(date: LocalDate = LocalDate.now()): LoadState<HeartRateStats> =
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

    suspend fun loadSleep(days: Int): LoadState<SleepStats> = load(sleepPermission) {
        val firstDay = LocalDate.now().minusDays(days - 1L)
        val start = firstDay.atStartOfDay(zone).toInstant()
        val sessions = readAll<SleepSessionRecord>(TimeRangeFilter.between(start, Instant.now()))
            .map { it.toSession() }
            .filter { !it.end.toLocalDate().isBefore(firstDay) }
        StatsCalculator.sleep(sessions)
    }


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
}
