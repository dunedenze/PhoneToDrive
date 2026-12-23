package com.example.phonetodrive

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/** Schedules [SyncWorker] with WorkManager. Runs only on unmetered (Wi-Fi) networks. */
object Scheduler {
    private const val PERIODIC = "phone_to_drive_periodic"
    private const val NOW = "phone_to_drive_now"

    private fun constraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()

    /** Applies the interval from [s]. An interval of 0 turns scheduled runs off. */
    fun apply(ctx: Context, s: Settings) {
        val wm = WorkManager.getInstance(ctx)
        if (s.intervalHours <= 0) {
            wm.cancelUniqueWork(PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<SyncWorker>(s.intervalHours, TimeUnit.HOURS)
            .setConstraints(constraints())
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun runNow(ctx: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints())
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }
}
