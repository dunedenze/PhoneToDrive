package com.example.phonetodrive

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import java.util.EnumSet

/**
 * Copies every file in the chosen phone folder (including subfolders) to the
 * USB drive on the router. A file is only deleted or moved after its copy on
 * the drive has been checked to be the same size.
 */
class SyncWorker(private val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val s = Settings.load(ctx)
        if (s.host.isBlank() || s.share.isBlank() || s.localFolderUri.isBlank()) {
            Settings.setStatus(ctx, "Not set up yet: fill in the form and choose a folder")
            return Result.failure()
        }
        return try {
            Settings.setStatus(ctx, sync(s))
            Result.success()
        } catch (e: Exception) {
            Settings.setStatus(ctx, "Failed: ${e.message ?: e.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun sync(s: Settings): String {
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(s.localFolderUri))
            ?: throw IllegalStateException("can't open the phone folder, choose it again")

        val files = mutableListOf<Pair<DocumentFile, String>>()
        collect(root, "", files)

        val base = s.remoteFolder.trim().trim('/', '\\').replace('/', '\\')
        var copied = 0
        var failed = 0
        var lastError = ""

        SMBClient().use { client ->
            client.connect(s.host).use { conn ->
                val session = conn.authenticate(
                    AuthenticationContext(s.user, s.password.toCharArray(), null)
                )
                val share = session.connectShare(s.share) as DiskShare
                if (base.isNotEmpty()) ensureRemoteDir(share, base)

                for ((file, rel) in files) {
                    if (isStopped) break
                    val relWin = rel.replace('/', '\\')
                    val remote = if (base.isEmpty()) relWin else "$base\\$relWin"
                    try {
                        ensureRemoteDir(share, remote.substringBeforeLast('\\', ""))
                        if (!upload(share, file, remote)) {
                            throw IllegalStateException("size mismatch on ${file.name}")
                        }
                        when (s.afterCopy) {
                            AfterCopy.KEEP -> Unit
                            AfterCopy.DELETE -> if (!file.delete()) {
                                throw IllegalStateException("couldn't delete ${file.name}")
                            }
                            AfterCopy.MOVE -> moveLocal(root, file, rel)
                        }
                        copied++
                    } catch (e: Exception) {
                        failed++
                        lastError = "${file.name}: ${e.message ?: e.javaClass.simpleName}"
                    }
                }
            }
        }

        val summary = if (isStopped) "Stopped early" else "Done"
        return buildString {
            append("$summary: $copied file(s) backed up")
            if (failed > 0) append(", $failed failed. Last error: $lastError")
        }
    }

    /** Lists all files under [dir], skipping the "backed up" folder. */
    private fun collect(dir: DocumentFile, rel: String, out: MutableList<Pair<DocumentFile, String>>) {
        for (f in dir.listFiles()) {
            val name = f.name ?: continue
            val path = if (rel.isEmpty()) name else "$rel/$name"
            if (f.isDirectory) {
                if (name != BACKUP_FOLDER) collect(f, path, out)
            } else if (f.isFile) {
                out.add(f to path)
            }
        }
    }

    private fun ensureRemoteDir(share: DiskShare, path: String) {
        var cur = ""
        for (part in path.split('\\').filter { it.isNotEmpty() }) {
            cur = if (cur.isEmpty()) part else "$cur\\$part"
            if (!share.folderExists(cur)) share.mkdir(cur)
        }
    }

    /** Uploads [src] to [remote]. Returns true when the copy on the drive is the same size. */
    private fun upload(share: DiskShare, src: DocumentFile, remote: String): Boolean {
        val size = src.length()
        if (share.fileExists(remote) &&
            share.getFileInformation(remote).standardInformation.endOfFile == size
        ) {
            return true // already backed up
        }
        share.openFile(
            remote,
            EnumSet.of(AccessMask.GENERIC_WRITE),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
            SMB2CreateDisposition.FILE_OVERWRITE_IF,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        ).use { remoteFile ->
            val input = ctx.contentResolver.openInputStream(src.uri)
                ?: throw IllegalStateException("can't read ${src.name}")
            input.use { inp ->
                remoteFile.outputStream.use { out -> inp.copyTo(out, 256 * 1024) }
            }
        }
        return share.getFileInformation(remote).standardInformation.endOfFile == size
    }

    /** "Move" option: copies the file into "backed up/<same subfolders>" and removes the original. */
    private fun moveLocal(root: DocumentFile, src: DocumentFile, rel: String) {
        val segments = listOf(BACKUP_FOLDER) + rel.split('/').dropLast(1)
        var dir = root
        for (seg in segments) {
            dir = dir.findFile(seg)?.takeIf { it.isDirectory }
                ?: dir.createDirectory(seg)
                ?: throw IllegalStateException("can't create folder $seg")
        }
        val name = rel.substringAfterLast('/')
        val dest = dir.findFile(name)?.takeIf { it.isFile }
            ?: dir.createFile(src.type ?: "application/octet-stream", name)
            ?: throw IllegalStateException("can't create $name in '$BACKUP_FOLDER'")

        val resolver = ctx.contentResolver
        val input = resolver.openInputStream(src.uri) ?: throw IllegalStateException("can't read $name")
        input.use { inp ->
            val out = resolver.openOutputStream(dest.uri, "wt")
                ?: throw IllegalStateException("can't write $name to '$BACKUP_FOLDER'")
            out.use { inp.copyTo(it) }
        }
        if (dest.length() != src.length()) throw IllegalStateException("local copy size mismatch on $name")
        if (!src.delete()) throw IllegalStateException("couldn't remove original $name after moving")
    }
}
