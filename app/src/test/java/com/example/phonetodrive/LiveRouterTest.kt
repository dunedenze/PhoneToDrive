package com.example.phonetodrive

import com.hierynomus.smbj.share.DiskShare
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

/**
 * Read-only check against a real router. Runs only when LIVE_ROUTER_HOST is set, for example:
 * LIVE_ROUTER_HOST=192.168.1.1 gradle testDebugUnitTest --tests "*LiveRouter*"
 */
class LiveRouterTest {

    @Test
    fun findsSharesOnRouter() {
        val host = System.getenv("LIVE_ROUTER_HOST")
        Assume.assumeTrue(!host.isNullOrBlank())

        val found = Smb.findShares(host!!, "", "")
        println("LIVE shares found: $found")
        assertTrue("expected the FOTOS share", found.contains("(usb2_sdb1)FOTOS"))

        val listing = Smb.withSession(host, "", "") { session ->
            val share = session.connectShare("(usb2_sdb1)FOTOS") as DiskShare
            share.list("").map { it.fileName }
        }
        assertTrue("FOTOS should be readable", listing.isNotEmpty())

        val test = Smb.testShare(host, "(usb2_sdb1)FOTOS", "", "", "Phone")
        println("LIVE test connection: $test")
        assertTrue(test.startsWith("Connected"))
    }
}
