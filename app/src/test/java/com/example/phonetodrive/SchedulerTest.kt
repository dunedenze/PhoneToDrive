package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class SchedulerTest {

    private val now = ZonedDateTime.of(2026, 12, 23, 10, 0, 0, 0, ZoneId.of("UTC"))

    @Test
    fun parsesHoursAndMinutes() {
        assertEquals(LocalTime.of(2, 0), Scheduler.parseTime("02:00"))
        assertEquals(LocalTime.of(23, 45), Scheduler.parseTime(" 23:45 "))
    }

    @Test
    fun rejectsBlankAndBadTimes() {
        assertNull(Scheduler.parseTime(""))
        assertNull(Scheduler.parseTime("25:00"))
        assertNull(Scheduler.parseTime("2am"))
    }

    @Test
    fun laterTodayWhenTimeHasNotPassed() {
        assertEquals(Duration.ofHours(1), Scheduler.delayUntil(LocalTime.of(11, 0), now))
    }

    @Test
    fun tomorrowWhenTimeHasPassed() {
        assertEquals(Duration.ofHours(16), Scheduler.delayUntil(LocalTime.of(2, 0), now))
    }
}
