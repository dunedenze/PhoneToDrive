package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class SchedulesTest {

    private fun job(schedule: String, time: String = "02:00", days: Set<Int> = emptySet(), monthDay: Int = 1) =
        FolderJob(id = "x", localUri = "u", schedule = schedule, time = time, days = days, monthDay = monthDay)

    private val zone = ZoneId.of("Europe/Madrid")

    @Test
    fun dailyRunsEveryDay() {
        val j = job(Schedules.DAILY)
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 12, 23)))
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 12, 25)))
    }

    @Test
    fun weeklyRunsOnlyOnChosenDays() {
        // 1 = Monday, 3 = Wednesday. 2026-12-23 is a Wednesday, 2026-12-24 a Thursday.
        val j = job(Schedules.WEEKLY, days = setOf(1, 3))
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 12, 23)))
        assertFalse(Schedules.isDue(j, LocalDate.of(2026, 12, 24)))
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 12, 28))) // Monday
    }

    @Test
    fun monthlyRunsOnTheChosenDay() {
        val j = job(Schedules.MONTHLY, monthDay = 15)
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 12, 15)))
        assertFalse(Schedules.isDue(j, LocalDate.of(2026, 12, 16)))
    }

    @Test
    fun monthlyUsesLastDayInShorterMonths() {
        val j = job(Schedules.MONTHLY, monthDay = 31)
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 2, 28)))
        assertTrue(Schedules.isDue(j, LocalDate.of(2026, 4, 30)))
        assertFalse(Schedules.isDue(j, LocalDate.of(2026, 4, 29)))
    }

    @Test
    fun offOrIncompleteSchedulesNeverRun() {
        assertFalse(Schedules.active(job(Schedules.OFF)))
        assertFalse(Schedules.active(job(Schedules.WEEKLY, days = emptySet())))
        assertFalse(Schedules.active(job(Schedules.MONTHLY, monthDay = 0)))
        assertFalse(Schedules.active(job(Schedules.DAILY, time = "")))
        assertFalse(Schedules.isDue(job(Schedules.OFF), LocalDate.of(2026, 12, 23)))
    }

    @Test
    fun nextRunIsLaterToday_whenTheTimeHasNotPassed() {
        val now = ZonedDateTime.of(2026, 12, 23, 1, 0, 0, 0, zone)
        val next = Schedules.nextRun(job(Schedules.DAILY, time = "02:00"), now)
        assertEquals(ZonedDateTime.of(2026, 12, 23, 2, 0, 0, 0, zone), next)
    }

    @Test
    fun nextRunSkipsToTheNextChosenWeekday() {
        // Wednesday 23 Dec, 10:00. Only Fridays at 09:00.
        val now = ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, zone)
        val next = Schedules.nextRun(job(Schedules.WEEKLY, time = "09:00", days = setOf(5)), now)
        assertEquals(ZonedDateTime.of(2026, 12, 25, 9, 0, 0, 0, zone), next)
    }

    @Test
    fun nextRunIsNullWhenOff() {
        val now = ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, zone)
        assertNull(Schedules.nextRun(job(Schedules.OFF), now))
    }

    @Test
    fun describesEachSchedule() {
        assertEquals("Every day at 02:00", Schedules.describe(job(Schedules.DAILY)))
        assertEquals("Every week on Mon, Wed at 09:00", Schedules.describe(job(Schedules.WEEKLY, "09:00", setOf(1, 3))))
        assertEquals("Day 15 of each month at 02:00", Schedules.describe(job(Schedules.MONTHLY, monthDay = 15)))
        assertEquals("Manual only", Schedules.describe(job(Schedules.OFF)))
    }
}
