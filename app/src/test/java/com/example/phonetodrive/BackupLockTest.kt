package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class BackupLockTest {

    @Test
    fun secondRunWaitsUntilTheFirstReleases() {
        assertTrue(BackupLock.acquire(stopped = { false }, onWaiting = { }))

        // While the first run holds the lock, a second run reports waiting and does not start.
        val waited = AtomicBoolean(false)
        val stop = AtomicBoolean(false)
        val t = Thread {
            Thread.sleep(300)
            stop.set(true) // give up so the test ends
        }
        t.start()
        val gotIt = BackupLock.acquire(stopped = { stop.get() }, onWaiting = { waited.set(true) })
        t.join()

        assertFalse(gotIt)
        assertTrue(waited.get())
        BackupLock.release()
    }

    @Test
    fun waitingRunStopsWhenStopIsPressed() {
        assertTrue(BackupLock.acquire(stopped = { false }, onWaiting = { }))
        val started = BackupLock.acquire(stopped = { true }, onWaiting = { })
        assertFalse(started)
        BackupLock.release()
    }

    @Test
    fun runStartsOnceTheLockIsFree() {
        assertTrue(BackupLock.acquire(stopped = { false }, onWaiting = { }))
        BackupLock.release()
        var waiting = 0
        assertTrue(BackupLock.acquire(stopped = { false }, onWaiting = { waiting++ }))
        assertEquals(0, waiting)
        BackupLock.release()
    }

    @Test
    fun busyFileHasAPlainMessage() {
        val msg = Smb.explain(RuntimeException("STATUS_SHARING_VIOLATION (0xc0000043) Create failed"))
        assertEquals("File is busy on the router. Restart the router if this repeats.", msg)
    }
}
