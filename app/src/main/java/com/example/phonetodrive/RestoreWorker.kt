package com.example.phonetodrive

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.share.DiskShare
import java.util.EnumSet

/**
 * Copies a folder from the drive back to the phone. It never overwrites: a file that
 * already exists on the phone with the same name is skipped. Nothing on the drive is changed.
 */
class RestoreWorker(private val ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        val settings = Settings.load(ctx)
        if (settings.passwordUnreadable) {
            return fail("the saved router password can't be read. Type it in again on the main screen.")
        }
        val remote = inputData.getString(Scheduler.KEY_REMOTE) ?: ""
        val localUri = inputData.getString(Scheduler.KEY_LOCAL) ?: ""
        val dest = DocumentFile.fromTreeUri(ctx, Uri.parse(localUri))
            ?: return fail("can't open the phone folder for the restore")

        var copied = 0
        var skipped = 0
        var failed = 0
        var lastError = ""
        return try {
            Smb.withSession(settings.host, settings.user, settings.password) { session ->
                val share = session.connectShare(settings.share) as DiskShare
                restoreDir(share, remote, dest) { result ->
                    when (result) {
                        Outcome.COPIED -> copied++
                        Outcome.SKIPPED -> skipped++
                        is Outcome.FAILED -> { failed++; lastError = result.reason }
                    }
                    if (isStopped) return@restoreDir false
                    setProgressAsync(workDataOf("done" to copied, "total" to 0, "current" to ""))
                    true
                }
            }
            val text = buildString {
                append(if (isStopped) "Restore stopped early: " else "Restore done: ")
                append("$copied copied, $skipped already on the phone")
                if (failed > 0) append(", $failed failed. Last error: $lastError")
            }
            Settings.addRun(ctx, text)
            Result.success()
        } catch (e: Exception) {
            fail(Smb.explain(e))
        }
    }

    private sealed class Outcome {
        object COPIED : Outcome()
        object SKIPPED : Outcome()
        class FAILED(val reason: String) : Outcome()
    }

    /** Walks [remote] on the drive and copies each file into [dest]. [onFile] returns false to stop. */
    private fun restoreDir(
        share: DiskShare,
        remote: String,
        dest: DocumentFile,
        onFile: (Outcome) -> Boolean,
    ): Boolean {
        val entries = share.list(remote)
        for (e in entries) {
            val name = e.fileName
            if (name == "." || name == "..") continue
            // Half-written files from an interrupted backup. They are never restored.
            if (name.endsWith(SyncWorker.TEMP_SUFFIX)) continue
            val path = if (remote.isEmpty()) name else "$remote\\$name"
            val isDir = (e.fileAttributes and com.hierynomus.msfscc.FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            if (isDir) {
                val sub = dest.findFile(name)?.takeIf { it.isDirectory } ?: dest.createDirectory(name)
                if (sub == null) {
                    if (!onFile(Outcome.FAILED("can't create folder $name"))) return false
                    continue
                }
                if (!restoreDir(share, path, sub, onFile)) return false
                continue
            }
            val outcome = restoreFile(share, path, name, e.endOfFile, dest)
            if (!onFile(outcome)) return false
        }
        return true
    }

    private fun restoreFile(share: DiskShare, path: String, name: String, size: Long, dest: DocumentFile): Outcome {
        val existing = dest.findFile(name)
        if (existing != null && existing.isFile) return Outcome.SKIPPED
        return try {
            val target = dest.createFile("application/octet-stream", name)
                ?: return Outcome.FAILED("can't create $name on the phone")
            share.openFile(
                path,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
                SMB2CreateDisposition.FILE_OPEN,
                null
            ).use { remoteFile ->
                ctx.contentResolver.openOutputStream(target.uri, "wt")?.use { out ->
                    remoteFile.inputStream.use { input -> input.copyTo(out, 256 * 1024) }
                } ?: return Outcome.FAILED("can't write $name on the phone")
            }
            if (target.length() != size) {
                target.delete()
                Outcome.FAILED("$name copied with the wrong size, so it was removed")
            } else {
                Outcome.COPIED
            }
        } catch (e: Exception) {
            Outcome.FAILED("$name: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fail(text: String): Result {
        Settings.addRun(ctx, "Restore failed: $text")
        return Result.failure()
    }
}
