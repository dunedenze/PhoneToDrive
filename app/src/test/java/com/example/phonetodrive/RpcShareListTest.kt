package com.example.phonetodrive

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Tests the share-list encoding and decoding without a network.
 * The reply bytes are built by hand from the NDR layout the parser expects,
 * so these tests check the code is self-consistent, not that a real router agrees.
 */
class RpcShareListTest {

    private class FakeIo(private val replies: List<ByteArray>) : RpcShareList.PipeIo {
        private var next = 0
        override fun transact(request: ByteArray): ByteArray = replies[next++]
        override fun read(buffer: ByteArray): Int = -1
    }

    private fun le16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF); o.write((v shr 8) and 0xFF)
    }

    private fun le32(o: ByteArrayOutputStream, v: Long) {
        for (i in 0 until 4) o.write(((v shr (8 * i)) and 0xFF).toInt())
    }

    private fun wString(o: ByteArrayOutputStream, text: String) {
        val units = text.length + 1
        le32(o, units.toLong()); le32(o, 0); le32(o, units.toLong())
        o.write(text.toByteArray(Charsets.UTF_16LE)); o.write(0); o.write(0)
        while (o.size() % 4 != 0) o.write(0)
    }

    /** A NetrShareEnum reply stub with the given (name, type, remark) entries. */
    private fun replyStub(entries: List<Triple<String, Long, String>>): ByteArray {
        val o = ByteArrayOutputStream()
        le32(o, 1); le32(o, 1); le32(o, 0x20004)              // level, union tag, container pointer
        le32(o, entries.size.toLong()); le32(o, 0x20008)      // entries read, buffer pointer
        le32(o, entries.size.toLong())                         // array size
        var ref = 0x20010L
        for ((_, type, remark) in entries) {
            le32(o, ref); ref += 4                             // name pointer
            le32(o, type)
            if (remark.isEmpty()) le32(o, 0) else { le32(o, ref); ref += 4 }
        }
        for ((name, _, remark) in entries) {
            wString(o, name)
            if (remark.isNotEmpty()) wString(o, remark)
        }
        le32(o, entries.size.toLong())                         // total entries
        le32(o, 0)                                             // resume handle pointer (null)
        le32(o, 0)                                             // return code: success
        return o.toByteArray()
    }

    /** Wraps a stub in a single-fragment response PDU. */
    private fun responsePdu(stub: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(5); o.write(0); o.write(2); o.write(3)
        o.write(0x10); o.write(0); o.write(0); o.write(0)
        le16(o, 24 + stub.size); le16(o, 0); le32(o, 2)
        le32(o, stub.size.toLong()); le16(o, 0); o.write(0); o.write(0)
        o.write(stub)
        return o.toByteArray()
    }

    /** A bind acknowledgement that accepts the one presentation context. */
    private fun bindAck(): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(5); o.write(0); o.write(12); o.write(3)
        o.write(0x10); o.write(0); o.write(0); o.write(0)
        le16(o, 56); le16(o, 0); le32(o, 1)
        le16(o, 4280); le16(o, 4280); le32(o, 0)   // max xmit, max recv, assoc group
        le16(o, 0)                                  // no secondary address
        le16(o, 0)                                  // padding to 4 bytes
        o.write(1); o.write(0); o.write(0); o.write(0) // one result
        le16(o, 0); le16(o, 0)                      // result: accepted, reason
        o.write(ByteArray(20))                      // transfer syntax
        return o.toByteArray()
    }

    @Test
    fun srvsvcUuidIsEncodedInWireOrder() {
        val hex = RpcShareList.uuidBytes("4b324fc8-1670-01d3-1278-5a47bf6ee188")
            .joinToString("") { "%02X".format(it) }
        assertEquals("C84F324B7016D30112785A47BF6EE188", hex)
    }

    @Test
    fun bindAndRequestHaveCorrectHeaders() {
        val bind = RpcShareList.bindPdu()
        assertEquals(11, bind[2].toInt())
        assertEquals(bind.size, (bind[8].toInt() and 0xFF) or ((bind[9].toInt() and 0xFF) shl 8))

        val req = RpcShareList.requestPdu("192.168.1.1")
        assertEquals(0, req[2].toInt())                              // request
        assertEquals(req.size, (req[8].toInt() and 0xFF) or ((req[9].toInt() and 0xFF) shl 8))
        assertEquals(15, (req[22].toInt() and 0xFF))                 // opnum: NetrShareEnum
    }

    @Test
    fun listsDiskSharesAndSkipsIpcAndHiddenShares() {
        val stub = replyStub(
            listOf(
                Triple("USB", 0L, ""),
                Triple("IPC$", 3L, "Remote IPC"),
                Triple("Photos", 0L, "Family photos"),
                Triple("ADMIN$", 0x80000000L, "Remote Admin"),
            )
        )
        val io = FakeIo(listOf(bindAck(), responsePdu(stub)))
        val names = RpcShareList.listDiskShares("192.168.1.1", io).map { it.name }
        assertEquals(listOf("USB", "Photos"), names)
    }
}
