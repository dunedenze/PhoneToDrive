package com.example.phonetodrive

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.share.DiskShare
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.EnumSet

/**
 * Backs up the phone folders to the USB drive. Runs every enabled folder, or only the one
 * named in its input. When a phone copy is going to be deleted or moved, the copy on the
 * drive is checked with SHA-256 first.
 */
class SyncWorker(private val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    private class Summary(val name: String, val copied: Int, val failed: Int, val lastError: String)

    override fun doWork(): Result {
        val settings = Settings.load(ctx)
        if (!settings.configured) {
            Settings.addRun(ctx, "Not set up yet: find the drive first")
            return Result.failure()
        }
        val only = inputData.getString(Scheduler.KEY_FOLDER)
        val jobs = Folders.load(ctx).filter { it.enabled && it.localUri.isNotEmpty() && (only == null || it.id == only) }
        if (jobs.isEmpty()) {
            Settings.addRun(ctx, "No folders to back up")
            return Result.success()
        }

        val results = mutableListOf<Summary>()
        return try {
            for (job in jobs) {
                if (isStopped) break
                results += syncFolder(settings, job)
            }
            val copied = results.sumOf { it.copied }
            val failed = results.sumOf { it.failed }
            val text = buildString {
                append(if (isStopped) "Stopped early: " else "Done: ")
                append(results.joinToString("; ") { "${it.name} ${it.copied} copied" })
                if (failed > 0) {
                    val err = results.lastOrNull { it.lastError.isNotEmpty() }?.lastError.orEmpty()
                    append(". $failed failed. Last error: $err")
                }
            }
            Settings.addRun(ctx, text)
            if (copied > 0 || failed > 0 || isStopped) notify(text)
            Result.success()
        } catch (e: Exception) {
            val msg = "Failed: ${Smb.explain(e)}"
            Settings.addRun(ctx, msg)
            notify(msg)
            Result.retry()
        }
    }

    private fun syncFolder(settings: Settings, job: FolderJob): Summary {
        val name = Folders.label(job.localUri).substringAfterLast(" › ")
        val root = DocumentFile.fromTreeUri(ctx, Uri.parse(job.localUri))
            ?: return Summary(name, 0, 1, "can't open the phone folder, choose it again")
        val verify = job.afterCopy != AfterCopy.KEEP

        val files = mutableListOf<Pair<DocumentFile, String>>()
        collect(root, "", job, files)

        val base = job.remoteFolder.trim().trim('/', '\\').replace('/', '\\')
        var copied = 0
        var failed = 0
        var lastError = ""

        Smb.withSession(settings.host, settings.user, settings.password) { session ->
            val share = session.connectShare(settings.share) as DiskShare
            if (base.isNotEmpty()) ensureRemoteDir(share, base)

            for ((file, rel) in files) {
                if (isStopped) break
                setProgressAsync(
                    workDataOf(
                        "done" to copied,
                        "total" to files.size,
                        "current" to "$name: ${file.name ?: ""}",
                    )
                )
                val relWin = rel.replace('/', '\\')
                val remote = if (base.isEmpty()) relWin else "$base\\$relWin"
                try {
                    ensureRemoteDir(share, remote.substringBeforeLast('\\', ""))
                    if (!upload(share, file, remote, verify)) {
                        throw IllegalStateException("copy on the drive doesn't match ${file.name}")
                    }
                    when (job.afterCopy) {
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
        return Summary(name, copied, failed, lastError)
    }

    /** Lists the files to back up under [dir], skipping the "backed up" folder and files the filters exclude. */
    private fun collect(dir: DocumentFile, rel: String, job: FolderJob, out: MutableList<Pair<DocumentFile, String>>) {
        for (f in dir.listFiles()) {
            val name = f.name ?: continue
            val path = if (rel.isEmpty()) name else "$rel/$name"
            if (f.isDirectory) {
                if (name != BACKUP_FOLDER) collect(f, path, job, out)
            } else if (f.isFile && Filters.allows(job, name, f.length())) {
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

    /**
     * Uploads [src] to [remote]. Returns true when the copy on the drive is good.
     * With [verify], the drive's copy is read back and its SHA-256 must match the phone file.
     */
    private fun upload(share: DiskShare, src: DocumentFile, remote: String, verify: Boolean): Boolean {
        val size = src.length()
        if (share.fileExists(remote) &&
            share.getFileInformation(remote).standardInformation.endOfFile == size
        ) {
            if (!verify || remoteHash(share, remote).contentEquals(localHash(src))) {
                return true // already backed up
            }
        }

        val digest = MessageDigest.getInstance("SHA-256")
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
            DigestInputStream(input, digest).use { din ->
                remoteFile.outputStream.use { out -> din.copyTo(out, 256 * 1024) }
            }
        }

        if (share.getFileInformation(remote).standardInformation.endOfFile != size) return false
        return !verify || remoteHash(share, remote).contentEquals(digest.digest())
    }

    private fun remoteHash(share: DiskShare, remote: String): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        share.openFile(
            remote,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
            SMB2CreateDisposition.FILE_OPEN,
            null
        ).use { f ->
            DigestInputStream(f.inputStream, md).use { din -> drain(din) }
        }
        return md.digest()
    }

    private fun localHash(src: DocumentFile): ByteArray {
        val input = ctx.contentResolver.openInputStream(src.uri)
            ?: throw IllegalStateException("can't read ${src.name}")
        val md = MessageDigest.getInstance("SHA-256")
        DigestInputStream(input, md).use { din -> drain(din) }
        return md.digest()
    }

    private fun drain(input: InputStream) {
        val buf = ByteArray(256 * 1024)
        while (input.read(buf) != -1) {
            // reading is enough: DigestInputStream updates the hash as it goes
        }
    }

    /** "Move" option: copies the file into "backed up/<same subfolders>", checks it, then removes the original. */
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
        val out = resolver.openOutputStream(dest.uri, "wt")
            ?: throw IllegalStateException("can't write $name to '$BACKUP_FOLDER'")
        val md = MessageDigest.getInstance("SHA-256")
        out.use { o -> DigestInputStream(input, md).use { din -> din.copyTo(o) } }

        if (dest.length() != src.length() || !localHash(dest).contentEquals(md.digest())) {
            throw IllegalStateException("local copy of $name doesn't match the original")
        }
        if (!src.delete()) throw IllegalStateException("couldn't remove original $name after moving")
    }

    private fun notify(text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Backup results", NotificationManager.IMPORTANCE_DEFAULT)
        )
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return // the user hasn't allowed notifications
        }
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Phone to Drive")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    ctx, 0, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()
        NotificationManagerCompat.from(ctx).notify(NOTIFY_ID, n)
    }

    private companion object {
        const val CHANNEL_ID = "backup_results"
        const val NOTIFY_ID = 1
    }
}
