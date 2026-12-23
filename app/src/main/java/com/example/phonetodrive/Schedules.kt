package com.example.phonetodrive

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

/**
 * When a folder is backed up on its own, without "Back up now".
 *
 * The app checks once a day at the chosen time (see [Scheduler]), and [isDue] decides
 * whether that day is one of the folder's backup days.
 */
object Schedules {
    const val OFF = "OFF"
    const val DAILY = "DAILY"
    /** Every week on the chosen days of the week. One day means every week on that day. */
    const val WEEKLY = "WEEKLY"
    /** Once a month on a chosen day. In shorter months it runs on the last day. */
    const val MONTHLY = "MONTHLY"

    /** A schedule runs only if it has a time, and weekly and monthly schedules have what they need. */
    fun active(job: FolderJob): Boolean = job.time.isNotEmpty() && when (job.schedule) {
        DAILY -> true
        WEEKLY -> job.days.isNotEmpty()
        MONTHLY -> job.monthDay in 1..31
        else -> false
    }

    /** True if a scheduled run should happen on [date]. */
    fun isDue(job: FolderJob, date: LocalDate): Boolean = active(job) && when (job.schedule) {
        DAILY -> true
        WEEKLY -> date.dayOfWeek.value in job.days
        MONTHLY -> date.dayOfMonth == minOf(job.monthDay, date.lengthOfMonth())
        else -> false
    }

    /** The next scheduled run after [now], or null if there is none in the next year. */
    fun nextRun(job: FolderJob, now: ZonedDateTime): ZonedDateTime? {
        if (!active(job)) return null
        val time = Scheduler.parseTime(job.time) ?: return null
        var date = now.toLocalDate()
        repeat(366) {
            if (isDue(job, date)) {
                val at = date.atTime(time).atZone(now.zone)
                if (at.isAfter(now)) return at
            }
            date = date.plusDays(1)
        }
        return null
    }

    /** Plain-language description, e.g. "Every day at 02:00" or "Mon, Wed at 09:00". */
    fun describe(job: FolderJob): String {
        if (!active(job)) return "Manual only"
        return when (job.schedule) {
            DAILY -> "Every day at ${job.time}"
            WEEKLY -> {
                val names = DayOfWeek.values()
                    .filter { it.value in job.days }
                    .joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) }
                "Every week on $names at ${job.time}"
            }
            MONTHLY -> "Day ${job.monthDay} of each month at ${job.time}"
            else -> "Manual only"
        }
    }
}
