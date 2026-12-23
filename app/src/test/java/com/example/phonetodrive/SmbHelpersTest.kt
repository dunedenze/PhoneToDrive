package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException

class SmbHelpersTest {

    @Test
    fun friendlyShareDropsTheVolumePrefix() {
        assertEquals("FOTOS", Smb.friendlyShare("(usb2_sdb1)FOTOS"))
        assertEquals("PRODUCCION WOMEX", Smb.friendlyShare("(usb2_sdb1)PRODUCCION WOMEX"))
        assertEquals("usb2_sdb1", Smb.friendlyShare("usb2_sdb1"))
    }

    @Test
    fun explainsLoginProblems() {
        val msg = Smb.explain(RuntimeException("STATUS_LOGON_FAILURE"))
        assertTrue(msg.contains("didn't accept the login"))
    }

    @Test
    fun explainsMissingShare() {
        val msg = Smb.explain(RuntimeException("STATUS_BAD_NETWORK_NAME"))
        assertTrue(msg.contains("share name"))
    }

    @Test
    fun explainsUnreachableRouter() {
        val msg = Smb.explain(ConnectException("Connection refused"))
        assertTrue(msg.contains("Can't reach the router"))
    }

    @Test
    fun keepsUnknownErrorsAsTheyAre() {
        assertEquals("something odd", Smb.explain(RuntimeException("something odd")))
    }
}
