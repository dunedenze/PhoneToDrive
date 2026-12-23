package com.example.phonetodrive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** Schedules [SyncWorker] with WorkManager. Runs only on unmetered (Wi-Fi) networks. */
object Scheduler {
    private const val DAILY = "phone_to_drive_daily"
    private const val NOW = "phone_to_drive_now"

    /** Tag on every backup job, so the app can watch their progress. */
    const val SYNC_TAG = "phone_to_drive_sync"

    private fun constraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    /** Parses "HH:mm" (e.g. "02:00"). Returns null for blank or invalid text. */
    fun parseTime(text: String): LocalTime? =
        runCatching { LocalTime.parse(text.trim()) }.getOrNull()

    /** Time from [now] until the next occurrence of [time]: later today, or tomorrow if it has passed. */
    fun delayUntil(time: LocalTime, now: ZonedDateTime): Duration {
        var next = now.toLocalDate().atTime(time).atZone(now.zone)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next)
    }

    /** Applies the daily time from [s]. A blank time turns scheduled runs off. */
    fun apply(ctx: Context, s: Settings) {
        val wm = WorkManager.getInstance(ctx)
        val time = parseTime(s.dailyTime)
        if (time == null) {
            wm.cancelUniqueWork(DAILY)
            return
        }
        val delay = delayUntil(time, ZonedDateTime.now())
        val request = PeriodicWorkRequestBuilder<SyncWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(constraints())
            .addTag(SYNC_TAG)
            .build()
        wm.enqueueUniquePeriodicWork(DAILY, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Stops the backup that is running. It stops after the file in progress, so a file is
     * never left half-copied or half-moved. The daily schedule is put back afterwards.
     */
    fun stop(ctx: Context, runningId: java.util.UUID?) {
        val wm = WorkManager.getInstance(ctx)
        wm.cancelUniqueWork(NOW)
        if (runningId != null) wm.cancelWorkById(runningId)
        // Cancelling a daily run also removes the daily schedule, so set it up again.
        apply(ctx, Settings.load(ctx))
    }

    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints())
            .addTag(SYNC_TAG)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }
}
