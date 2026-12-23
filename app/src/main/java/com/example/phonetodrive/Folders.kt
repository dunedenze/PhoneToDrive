package com.example.phonetodrive

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One phone folder to back up, with its own destination on the drive, after-copy choice,
 * schedule, and file filters.
 */
data class FolderJob(
    val id: String,
    val localUri: String,
    /** Folder on the drive, e.g. "Phone". Blank means the top of the share. */
    val remoteFolder: String = "",
    val afterCopy: AfterCopy = AfterCopy.KEEP,
    /** When it runs on its own: one of [Schedules] OFF, DAILY, WEEKLY or MONTHLY. */
    val schedule: String = Schedules.OFF,
    /** Run time "HH:mm" for scheduled runs. */
    val time: String = "",
    /** For WEEKLY: days of the week, 1 = Monday to 7 = Sunday. */
    val days: Set<Int> = emptySet(),
    /** For MONTHLY: day of the month, 1 to 31. Shorter months use their last day. */
    val monthDay: Int = 1,
    /** Groups to include: PHOTOS, VIDEOS, AUDIO, DOCUMENTS, OTHER. Empty means all files. */
    val types: Set<String> = emptySet(),
    /** Skip files larger than this many MB. 0 means no limit. */
    val maxMb: Long = 0,
    val enabled: Boolean = true,
) {
    /** A short description for the folder list, e.g. "Keep after copy · Every day at 02:00 · photos". */
    fun summary(): String {
        val after = when (afterCopy) {
            AfterCopy.KEEP -> "Keep"
            AfterCopy.MOVE -> "Move"
            AfterCopy.DELETE -> "Delete"
        }
        val kinds = if (types.isEmpty()) "all files" else types.joinToString(", ") { Filters.label(it) }
        return "$after after copy · ${Schedules.describe(this)} · $kinds"
    }
}

/** Decides which files a folder backs up. Pure logic, so it is easy to test. */
object Filters {
    val GROUPS = listOf("PHOTOS", "VIDEOS", "AUDIO", "DOCUMENTS", "OTHER")

    private val byExtension: Map<String, String> = buildMap {
        listOf("jpg", "jpeg", "png", "heic", "heif", "gif", "webp", "dng", "raw", "bmp").forEach { put(it, "PHOTOS") }
        listOf("mp4", "mov", "3gp", "mkv", "avi", "webm").forEach { put(it, "VIDEOS") }
        listOf("mp3", "m4a", "wav", "aac", "ogg", "flac", "amr").forEach { put(it, "AUDIO") }
        listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "csv").forEach { put(it, "DOCUMENTS") }
    }

    fun groupOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return byExtension[ext] ?: "OTHER"
    }

    fun label(group: String): String = when (group) {
        "PHOTOS" -> "photos"
        "VIDEOS" -> "videos"
        "AUDIO" -> "audio"
        "DOCUMENTS" -> "documents"
        else -> "other files"
    }

    fun allows(job: FolderJob, name: String, sizeBytes: Long): Boolean {
        if (job.types.isNotEmpty() && groupOf(name) !in job.types) return false
        if (job.maxMb > 0 && sizeBytes > job.maxMb * 1024L * 1024L) return false
        return true
    }
}

/** Saves and loads folder jobs. Version 2 kept one folder in the main settings; that is moved here once. */
object Folders {
    private const val KEY = "folders"

    fun load(ctx: Context): List<FolderJob> {
        val p = Settings.legacyFolderPrefs(ctx)
        if (!p.contains(KEY)) migrateFromVersion2(ctx)
        val arr = JSONArray(p.getString(KEY, "[]") ?: "[]")
        return (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
    }

    fun saveAll(ctx: Context, folders: List<FolderJob>) {
        val arr = JSONArray()
        folders.forEach { arr.put(toJson(it)) }
        Settings.legacyFolderPrefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun upsert(ctx: Context, job: FolderJob) {
        val current = load(ctx).filter { it.id != job.id }
        saveAll(ctx, current + job)
    }

    fun delete(ctx: Context, id: String) {
        saveAll(ctx, load(ctx).filter { it.id != id })
    }

    fun newId(): String = UUID.randomUUID().toString()

    /** A readable name for a folder on the phone, e.g. "Phone storage › DCIM/Camera". */
    fun label(uri: String): String {
        if (uri.isEmpty()) return "No folder chosen"
        val docId = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(uri)) }.getOrNull()
            ?: return "Folder chosen"
        val volume = docId.substringBefore(':')
        val path = docId.substringAfter(':', "")
        val where = if (volume == "primary") "Phone storage" else "SD card"
        return if (path.isEmpty()) where else "$where › $path"
    }

    /** Version 2 stored one folder under plain keys. Turn it into a folder job the first time. */
    private fun migrateFromVersion2(ctx: Context) {
        val p = Settings.legacyFolderPrefs(ctx)
        val uri = p.getString("localFolderUri", "") ?: ""
        val jobs = if (uri.isEmpty()) emptyList() else listOf(
            FolderJob(
                id = newId(),
                localUri = uri,
                remoteFolder = p.getString("remoteFolder", "") ?: "",
                afterCopy = runCatching { AfterCopy.valueOf(p.getString("afterCopy", "KEEP") ?: "KEEP") }
                    .getOrDefault(AfterCopy.KEEP),
                schedule = if (p.getString("dailyTime", "").isNullOrEmpty()) Schedules.OFF else Schedules.DAILY,
                time = p.getString("dailyTime", "") ?: "",
            )
        )
        saveAll(ctx, jobs)
    }

    private fun toJson(j: FolderJob): JSONObject = JSONObject()
        .put("id", j.id)
        .put("localUri", j.localUri)
        .put("remoteFolder", j.remoteFolder)
        .put("afterCopy", j.afterCopy.name)
        .put("schedule", j.schedule)
        .put("time", j.time)
        .put("days", JSONArray(j.days.toList()))
        .put("monthDay", j.monthDay)
        .put("types", JSONArray(j.types.toList()))
        .put("maxMb", j.maxMb)
        .put("enabled", j.enabled)

    private fun fromJson(o: JSONObject): FolderJob {
        val types = o.optJSONArray("types") ?: JSONArray()
        return FolderJob(
            id = o.getString("id"),
            localUri = o.getString("localUri"),
            remoteFolder = o.optString("remoteFolder", ""),
            afterCopy = runCatching { AfterCopy.valueOf(o.optString("afterCopy", "KEEP")) }.getOrDefault(AfterCopy.KEEP),
            schedule = o.optString("schedule", "").ifEmpty {
                // Folders saved before schedules had only a daily time.
                if (o.optString("dailyTime", "").isNotEmpty()) Schedules.DAILY else Schedules.OFF
            },
            time = o.optString("time", "").ifEmpty { o.optString("dailyTime", "") },
            days = o.optJSONArray("days")?.let { arr -> (0 until arr.length()).map { arr.getInt(it) }.toSet() }
                ?: emptySet(),
            monthDay = o.optInt("monthDay", 1),
            types = (0 until types.length()).map { types.getString(it) }.toSet(),
            maxMb = o.optLong("maxMb", 0L),
            enabled = o.optBoolean("enabled", true),
        )
    }
}
