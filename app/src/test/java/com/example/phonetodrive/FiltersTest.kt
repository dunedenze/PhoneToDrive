package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FiltersTest {

    private fun job(types: Set<String> = emptySet(), maxMb: Long = 0) =
        FolderJob(id = "x", localUri = "uri", types = types, maxMb = maxMb)

    @Test
    fun groupsFilesByExtension() {
        assertEquals("PHOTOS", Filters.groupOf("IMG_001.JPG"))
        assertEquals("VIDEOS", Filters.groupOf("clip.mp4"))
        assertEquals("AUDIO", Filters.groupOf("voice.m4a"))
        assertEquals("DOCUMENTS", Filters.groupOf("contract.pdf"))
        assertEquals("OTHER", Filters.groupOf("data.xyz"))
        assertEquals("OTHER", Filters.groupOf("noextension"))
    }

    @Test
    fun noFiltersAllowsEverything() {
        assertTrue(Filters.allows(job(), "anything.xyz", 999_999_999_999L))
    }

    @Test
    fun typeFilterKeepsOnlyChosenGroups() {
        val photosOnly = job(types = setOf("PHOTOS"))
        assertTrue(Filters.allows(photosOnly, "a.jpg", 10))
        assertFalse(Filters.allows(photosOnly, "a.mp4", 10))
    }

    @Test
    fun sizeLimitSkipsLargeFiles() {
        val limited = job(maxMb = 2)
        val twoMb = 2L * 1024 * 1024
        assertTrue(Filters.allows(limited, "small.jpg", twoMb))
        assertFalse(Filters.allows(limited, "big.jpg", twoMb + 1))
    }

    @Test
    fun summaryDescribesTheFolder() {
        val text = FolderJob(
            id = "x", localUri = "u", afterCopy = AfterCopy.MOVE,
            schedule = Schedules.DAILY, time = "02:00", types = setOf("PHOTOS"),
        ).summary()
        assertEquals("Move after copy · Every day at 02:00 · photos", text)
    }
}
