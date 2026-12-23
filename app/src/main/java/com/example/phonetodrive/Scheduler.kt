package com.example.phonetodrive

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Schedules and starts the backup and restore jobs. Runs only on Wi-Fi (unmetered networks). */
object Scheduler {
    /** Tag on every backup job, so the app can watch progress. */
    const val SYNC_TAG = "phone_to_drive_sync"
    /** Tag on restore jobs. */
    const val RESTORE_TAG = "phone_to_drive_restore"
    /** Input key naming the one folder a scheduled job should back up. */
    const val KEY_FOLDER = "folderId"
    const val KEY_REMOTE = "remotePath"
    const val KEY_LOCAL = "localUri"

    private const val NOW = "phone_to_drive_now"
    private const val RESTORE = "phone_to_drive_restore_job"

    private fun dailyName(folderId: String) = "phone_to_drive_daily_$folderId"

    private fun constraints(chargingOnly: Boolean): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresCharging(chargingOnly)
            .build()

    /** Parses "HH:mm" (e.g. "02:00"). Returns null for blank or invalid text. */
    fun parseTime(text: String): LocalTime? =
        runCatching { LocalTime.parse(text.trim()) }.getOrNull()

    /** Time from [now] until the next occurrence of [time]: later today, or tomorrow if it has passed. */
    fun delayUntil(time: LocalTime, now: ZonedDateTime): Duration {
        var next = now.toLocalDate().atTime(time).atZone(now.zone)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next)
    }

    /** Sets up the daily run for one folder. A blank time removes its schedule. */
    fun apply(ctx: Context, job: FolderJob, chargingOnly: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        val time = parseTime(job.time)
        if (!Schedules.active(job) || time == null) {
            wm.cancelUniqueWork(dailyName(job.id))
            return
        }
        val delay = delayUntil(time, ZonedDateTime.now())
        val request = PeriodicWorkRequestBuilder<SyncWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(constraints(chargingOnly))
            .setInputData(Data.Builder().putString(KEY_FOLDER, job.id).build())
            .addTag(SYNC_TAG)
            .build()
        wm.enqueueUniquePeriodicWork(dailyName(job.id), ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Re-applies every folder's schedule, e.g. after the charging option changes. */
    fun applyAll(ctx: Context) {
        val settings = Settings.load(ctx)
        Folders.load(ctx).forEach { apply(ctx, it, settings.chargingOnly) }
    }

    fun cancelFolder(ctx: Context, folderId: String) {
        WorkManager.getInstance(ctx).cancelUniqueWork(dailyName(folderId))
    }

    /** Backs up every enabled folder now. */
    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints(chargingOnly = false))
            .addTag(SYNC_TAG)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * Stops the backup that is running. It stops after the file in progress, so a file is
     * never left half-copied or half-moved. The daily schedules are put back afterwards.
     */
    fun stop(ctx: Context, runningId: UUID?) {
        val wm = WorkManager.getInstance(ctx)
        wm.cancelUniqueWork(NOW)
        if (runningId != null) wm.cancelWorkById(runningId)
        // Cancelling a daily run also removes its schedule, so set them up again.
        applyAll(ctx)
    }

    /** Copies files from [remotePath] on the drive into the phone folder [localUri]. Never overwrites. */
    fun restore(ctx: Context, remotePath: String, localUri: String) {
        val request = OneTimeWorkRequestBuilder<RestoreWorker>()
            .setInputData(
                Data.Builder()
                    .putString(KEY_REMOTE, remotePath)
                    .putString(KEY_LOCAL, localUri)
                    .build()
            )
            .addTag(RESTORE_TAG)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(RESTORE, ExistingWorkPolicy.KEEP, request)
    }
}
