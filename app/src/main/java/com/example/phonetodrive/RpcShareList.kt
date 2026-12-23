package com.example.phonetodrive

import java.io.ByteArrayOutputStream

/**
 * Asks the file server for its list of shares: DCE/RPC call NetrShareEnum (level 1)
 * over the "srvsvc" named pipe. smbj has no built-in way to do this, so the wire
 * format is written out here.
 */
object RpcShareList {

    /** The part of an open named pipe this code needs. Lets the logic be tested without a network. */
    interface PipeIo {
        fun transact(request: ByteArray): ByteArray
        fun read(buffer: ByteArray): Int
    }

    data class ShareEntry(val name: String, val type: Long, val remark: String)

    private const val SRVSVC_UUID = "4b324fc8-1670-01d3-1278-5a47bf6ee188"
    private const val NDR_UUID = "8a885d04-1ceb-11c9-9fe8-08002b104860"
    private const val OPNUM_NET_SHARE_ENUM = 15
    private const val HEADER_LEN = 16
    private const val RESPONSE_HEADER_LEN = 24 // header + alloc hint + context id + cancel count + reserved
    private const val PTYPE_REQUEST = 0
    private const val PTYPE_RESPONSE = 2
    private const val PTYPE_FAULT = 3
    private const val PTYPE_BIND = 11
    private const val PTYPE_BIND_ACK = 12
    private const val FLAG_LAST = 0x02
    private const val FLAG_FIRST_LAST = 0x03

    /** Returns the disk shares on the server: no IPC$, printers, or hidden "$" shares. */
    fun listDiskShares(host: String, io: PipeIo): List<ShareEntry> {
        val ack = io.transact(bindPdu())
        if (ack.size < HEADER_LEN || ptype(ack) != PTYPE_BIND_ACK) {
            throw IllegalStateException("file server refused the share-list request")
        }
        // Bind ack: the context result sits after the secondary address, padded to 4 bytes.
        var p = 26 + u16(ack, 24)
        p = (p + 3) and 3.inv()
        val result = u16(ack, p + 4)
        if (result != 0) throw IllegalStateException("file server didn't accept the share service (result $result)")
        val stub = exchange(io, requestPdu(host))
        return parseNetShareEnumStub(stub).filter { (it.type and 0xFFFF) == 0L && !it.name.endsWith("$") }
    }

    /** Reads the reply to the request, joining fragments if the reply was split. */
    private fun exchange(io: PipeIo, request: ByteArray): ByteArray {
        val stub = ByteArrayOutputStream()
        var buf = io.transact(request)
        while (true) {
            buf = pull(io, buf, HEADER_LEN)
            val fragLen = u16(buf, 8)
            buf = pull(io, buf, fragLen)
            val pdu = buf.copyOfRange(0, fragLen)
            buf = buf.copyOfRange(fragLen, buf.size)

            when (ptype(pdu)) {
                PTYPE_FAULT -> {
                    val status = if (pdu.size >= 28) (u16(pdu, 24) or (u16(pdu, 26) shl 16)) else -1
                    throw IllegalStateException("file server returned an error (fault 0x%08X)".format(status))
                }
                PTYPE_RESPONSE -> Unit
                else -> throw IllegalStateException("unexpected reply from file server")
            }
            stub.write(pdu, RESPONSE_HEADER_LEN, fragLen - RESPONSE_HEADER_LEN)
            if ((pdu[3].toInt() and FLAG_LAST) != 0) break
        }
        return stub.toByteArray()
    }

    /** Reads from the pipe until [buf] holds at least [need] bytes. */
    private fun pull(io: PipeIo, buf: ByteArray, need: Int): ByteArray {
        var out = buf
        val chunk = ByteArray(4096)
        while (out.size < need) {
            val n = io.read(chunk)
            if (n <= 0) throw IllegalStateException("share list reply was cut short")
            out += chunk.copyOf(n)
        }
        return out
    }

    // ---- request and reply framing ----------------------------------------

    internal fun bindPdu(): ByteArray {
        val b = ByteArrayOutputStream()
        le16(b, 4280); le16(b, 4280); le32(b, 0)
        b.write(1); b.write(0); b.write(0); b.write(0) // one context item, then padding
        le16(b, 0); b.write(1); b.write(0)             // context id 0, one transfer syntax
        b.write(uuidBytes(SRVSVC_UUID)); le32(b, 3)    // abstract syntax: srvsvc v3.0
        b.write(uuidBytes(NDR_UUID)); le32(b, 2)       // transfer syntax: NDR v2.0
        return pdu(PTYPE_BIND, 1, b.toByteArray())
    }

    internal fun requestPdu(host: String): ByteArray {
        val stub = netShareEnumStub(host)
        val body = ByteArrayOutputStream()
        le32(body, stub.size.toLong()) // alloc hint
        le16(body, 0)                  // presentation context id
        le16(body, OPNUM_NET_SHARE_ENUM)
        body.write(stub)
        return pdu(PTYPE_REQUEST, 2, body.toByteArray())
    }

    private fun pdu(type: Int, callId: Int, body: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(5); o.write(0); o.write(type); o.write(FLAG_FIRST_LAST)
        o.write(0x10); o.write(0); o.write(0); o.write(0) // little-endian, ASCII
        le16(o, HEADER_LEN + body.size)
        le16(o, 0)                                         // no auth trailer
        le32(o, callId.toLong())
        o.write(body)
        return o.toByteArray()
    }

    /** NetrShareEnum stub: server name, info level 1, max length, no resume handle. */
    private fun netShareEnumStub(host: String): ByteArray {
        val s = ByteArrayOutputStream()
        // Fixed parts, in order: server name pointer, level, union tag, container pointer,
        // preferred max length, resume handle pointer.
        le32(s, 0); le32(s, 1); le32(s, 1); le32(s, 0x00020004)
        le32(s, 0xFFFFFFFFL); le32(s, 0)
        // Deferred parts: container with zero entries and no buffer.
        le32(s, 0); le32(s, 0)
        return s.toByteArray()
    }

    // ---- reply parsing ----------------------------------------------------

    internal fun parseNetShareEnumStub(stub: ByteArray): List<ShareEntry> {
        val r = Ndr(stub)
        r.u32()                                   // level
        r.u32()                                   // union tag
        if (r.u32() == 0L) throw IllegalStateException("no share list in reply")
        r.u32()                                   // entries read
        val bufferPtr = r.u32()

        val entries = mutableListOf<ShareEntry>()
        if (bufferPtr != 0L) {
            val count = r.u32().toInt()
            val rows = List(count) { Triple(r.u32(), r.u32(), r.u32()) }
            for ((namePtr, type, remarkPtr) in rows) {
                val name = if (namePtr != 0L) r.wString() else ""
                val remark = if (remarkPtr != 0L) r.wString() else ""
                entries += ShareEntry(name, type, remark)
            }
        }
        r.u32()                                   // total entries
        if (r.u32() != 0L) r.u32()                // resume handle pointer and value
        val status = r.u32()
        if (status != 0L) throw IllegalStateException("file server refused the share list (code $status)")
        return entries
    }

    // ---- low-level encoding -----------------------------------------------

    /** Writes a UUID text form in the mixed-endian wire format. */
    internal fun uuidBytes(text: String): ByteArray {
        val hex = text.replace("-", "")
        val raw = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        reverseRange(raw, 0, 4) // time_low
        reverseRange(raw, 4, 6) // time_mid
        reverseRange(raw, 6, 8) // time_hi_and_version
        return raw
    }

    private fun reverseRange(a: ByteArray, from: Int, to: Int) {
        var i = from
        var j = to - 1
        while (i < j) {
            val t = a[i]; a[i] = a[j]; a[j] = t
            i++; j--
        }
    }

    /** NDR conformant varying string: counts, UTF-16 characters with a terminating null, padded to 4 bytes. */
    private fun writeWString(o: ByteArrayOutputStream, text: String) {
        val units = text.length + 1
        le32(o, units.toLong()); le32(o, 0); le32(o, units.toLong())
        o.write(text.toByteArray(Charsets.UTF_16LE))
        o.write(0); o.write(0)
        while (o.size() % 4 != 0) o.write(0)
    }

    private fun le16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF); o.write((v shr 8) and 0xFF)
    }

    private fun le32(o: ByteArrayOutputStream, v: Long) {
        for (i in 0 until 4) o.write(((v shr (8 * i)) and 0xFF).toInt())
    }

    private fun u16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun ptype(b: ByteArray): Int = b[2].toInt() and 0xFF

    /** Reads NDR values in order, aligning each to 4 bytes. */
    private class Ndr(private val b: ByteArray) {
        private var p = 0

        private fun align4() {
            p = (p + 3) and 3.inv()
        }

        fun u32(): Long {
            align4()
            val v = (b[p].toLong() and 0xFF) or
                ((b[p + 1].toLong() and 0xFF) shl 8) or
                ((b[p + 2].toLong() and 0xFF) shl 16) or
                ((b[p + 3].toLong() and 0xFF) shl 24)
            p += 4
            return v
        }

        fun wString(): String {
            u32(); u32()                          // max count, offset
            val actual = u32().toInt()           // actual count, in characters including the null
            val text = String(b, p, actual * 2, Charsets.UTF_16LE)
            p += actual * 2
            align4()
            return text.trimEnd('\u0000')
        }
    }
}
