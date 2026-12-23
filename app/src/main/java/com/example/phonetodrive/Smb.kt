package com.example.phonetodrive

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.PipeShare
import java.util.EnumSet

/** Connecting to the router's file server, and finding its drives. */
object Smb {

    /** Share names routers commonly use for a USB drive. Used if the share list can't be read. */
    private val COMMON_NAMES = listOf(
        "USB", "usb", "sda1", "sdb1", "sdc1", "Storage", "storage", "share", "Share",
        "Public", "public", "disk", "Disk", "Data", "data", "volume1", "Volume",
    )

    /**
     * Login attempts in order: the typed username if there is one; otherwise an
     * anonymous login, then a guest login. Routers with no login need the last two.
     */
    fun authChain(user: String, password: String): List<AuthenticationContext> =
        if (user.isNotBlank()) listOf(AuthenticationContext(user, password.toCharArray(), null))
        else listOf(AuthenticationContext.anonymous(), AuthenticationContext.guest())

    /** Runs [block] in a session, trying each login in [authChain] until one works. */
    fun <T> withSession(host: String, user: String, password: String, block: (Session) -> T): T {
        var lastError: Exception? = null
        SMBClient().use { client ->
            client.connect(host).use { conn ->
                for (ctx in authChain(user, password)) {
                    try {
                        return conn.authenticate(ctx).use { session -> block(session) }
                    } catch (e: Exception) {
                        lastError = e
                    }
                }
            }
        }
        throw lastError ?: IllegalStateException("no login was tried")
    }

    /**
     * Finds the drives on the router: first by asking for the share list, then by
     * trying common share names. Returns the names found, without duplicates.
     */
    fun findShares(host: String, user: String, password: String): List<String> =
        withSession(host, user, password) { session ->
            val listed = try {
                listViaRpc(host, session).map { it.name }
            } catch (e: Exception) {
                emptyList()
            }
            val probed = COMMON_NAMES.filter { name ->
                try {
                    session.connectShare(name) is DiskShare
                } catch (e: Exception) {
                    false
                }
            }
            (listed + probed).distinct()
        }

    /** "(usb2_sdb1)FOTOS" shows as "FOTOS". The real name is still used to connect. */
    fun friendlyShare(name: String): String =
        name.replace(Regex("^\\([^)]*\\)"), "").ifBlank { name }

    /** A short, plain-language reason for a connection error, with what to check. */
    fun explain(e: Throwable): String {
        val text = (e.message ?: "") + " " + e.javaClass.simpleName
        return when {
            text.contains("SHARING_VIOLATION", ignoreCase = true) || text.contains("c0000043", ignoreCase = true) ->
                "File is busy on the router. Restart the router if this repeats."
            text.contains("LOGON") || text.contains("ACCESS_DENIED") ->
                "The router didn't accept the login. If it asks for a username and password, type them in and try again."
            text.contains("BAD_NETWORK_NAME") || text.contains("OBJECT_NAME_NOT_FOUND") ||
                text.contains("OBJECT_PATH_NOT_FOUND") ->
                "That share name isn't on the router. Check the name in the router's USB settings."
            e is java.net.ConnectException || e is java.net.SocketTimeoutException ||
                e is java.net.UnknownHostException || text.contains("timed out", ignoreCase = true) ->
                "Can't reach the router. Check the phone is on your home Wi-Fi and file sharing is on in the router."
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    /**
     * Checks the login and the share without writing anything. Returns a message for the
     * user. Throws if the router can't be reached or the login fails.
     */
    fun testShare(host: String, share: String, user: String, password: String, remoteFolder: String): String =
        withSession(host, user, password) { session ->
            val disk = session.connectShare(share) as? DiskShare
                ?: return@withSession "\"$share\" is not a drive share."
            val base = remoteFolder.trim().trim('/', '\\').replace('/', '\\')
            if (base.isNotEmpty() && !disk.folderExists(base)) {
                "Connected to \"$share\". The folder \"$base\" will be created on the first run."
            } else {
                "Connected to \"$share\". The router and drive are ready."
            }
        }

    private fun listViaRpc(host: String, session: Session): List<RpcShareList.ShareEntry> {
        val ipc = session.connectShare("IPC\$") as PipeShare
        val pipe = ipc.open(
            "srvsvc",
            SMB2ImpersonationLevel.Impersonation,
            EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
            null,
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE),
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
        return pipe.use { p ->
            RpcShareList.listDiskShares(host, object : RpcShareList.PipeIo {
                override fun transact(request: ByteArray): ByteArray = p.transact(request)
                override fun read(buffer: ByteArray): Int = p.read(buffer)
            })
        }
    }
}
