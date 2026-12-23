package com.example.phonetodrive

import android.content.Context
import java.text.DateFormat
import java.util.Date

/** Name of the folder used by the "Move" option. */
const val BACKUP_FOLDER = "backed up"

enum class AfterCopy { KEEP, DELETE, MOVE }

data class Settings(
    val host: String = "",
    val share: String = "",
    val user: String = "",
    val password: String = "",
    val remoteFolder: String = "",
    val localFolderUri: String = "",
    val afterCopy: AfterCopy = AfterCopy.KEEP,
    /** Time of day for the daily run, "HH:mm". Blank means only "Run now". */
    val dailyTime: String = "02:00",
) {
    fun save(ctx: Context) {
        prefs(ctx).edit()
            .putString("host", host)
            .putString("share", share)
            .putString("user", user)
            .putString("password", password)
            .putString("remoteFolder", remoteFolder)
            .putString("localFolderUri", localFolderUri)
            .putString("afterCopy", afterCopy.name)
            .putString("dailyTime", dailyTime)
            .apply()
    }

    companion object {
        private fun prefs(ctx: Context) =
            ctx.getSharedPreferences("phone_to_drive", Context.MODE_PRIVATE)

        fun load(ctx: Context): Settings {
            val p = prefs(ctx)
            return Settings(
                host = p.getString("host", "") ?: "",
                share = p.getString("share", "") ?: "",
                user = p.getString("user", "") ?: "",
                password = p.getString("password", "") ?: "",
                remoteFolder = p.getString("remoteFolder", "") ?: "",
                localFolderUri = p.getString("localFolderUri", "") ?: "",
                afterCopy = AfterCopy.valueOf(p.getString("afterCopy", AfterCopy.KEEP.name) ?: AfterCopy.KEEP.name),
                dailyTime = p.getString("dailyTime", "02:00") ?: "02:00",
            )
        }

        fun setStatus(ctx: Context, text: String) {
            val stamp = DateFormat.getDateTimeInstance().format(Date())
            prefs(ctx).edit().putString("lastStatus", "$stamp: $text").apply()
        }

        fun lastStatus(ctx: Context): String =
            prefs(ctx).getString("lastStatus", "No runs yet") ?: "No runs yet"
    }
}
