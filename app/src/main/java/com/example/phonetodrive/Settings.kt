package com.example.phonetodrive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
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
            .putString("passwordEnc", if (password.isEmpty()) "" else SecureStore.encrypt(password))
            .remove("password") // plain-text copy from older versions
            .putString("remoteFolder", remoteFolder)
            .putString("localFolderUri", localFolderUri)
            .putString("afterCopy", afterCopy.name)
            .putString("dailyTime", dailyTime)
            .apply()
    }

    companion object {
        private const val HISTORY_LIMIT = 10

        private fun prefs(ctx: Context) =
            ctx.getSharedPreferences("phone_to_drive", Context.MODE_PRIVATE)

        fun load(ctx: Context): Settings {
            val p = prefs(ctx)
            val enc = p.getString("passwordEnc", "") ?: ""
            val password = if (enc.isNotEmpty()) {
                runCatching { SecureStore.decrypt(enc) }.getOrDefault("")
            } else {
                p.getString("password", "") ?: ""
            }
            val s = Settings(
                host = p.getString("host", "") ?: "",
                share = p.getString("share", "") ?: "",
                user = p.getString("user", "") ?: "",
                password = password,
                remoteFolder = p.getString("remoteFolder", "") ?: "",
                localFolderUri = p.getString("localFolderUri", "") ?: "",
                afterCopy = AfterCopy.valueOf(p.getString("afterCopy", AfterCopy.KEEP.name) ?: AfterCopy.KEEP.name),
                dailyTime = p.getString("dailyTime", "02:00") ?: "02:00",
            )
            // Move an older plain-text password into encrypted storage.
            if (p.contains("password")) s.save(ctx)
            return s
        }

        /** Adds a line to the run history, keeping the newest [HISTORY_LIMIT] entries. */
        fun addRun(ctx: Context, text: String) {
            val p = prefs(ctx)
            val old = JSONArray(p.getString("history", "[]") ?: "[]")
            val updated = JSONArray()
            val stamp = DateFormat.getDateTimeInstance().format(Date())
            updated.put(JSONObject().put("t", stamp).put("s", text))
            for (i in 0 until minOf(old.length(), HISTORY_LIMIT - 1)) updated.put(old.get(i))
            p.edit().putString("history", updated.toString()).apply()
        }

        /** Past runs, newest first, as "time: result". */
        fun history(ctx: Context): List<String> {
            val arr = JSONArray(prefs(ctx).getString("history", "[]") ?: "[]")
            return (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                "${o.getString("t")}: ${o.getString("s")}"
            }
        }

        fun lastStatus(ctx: Context): String = history(ctx).firstOrNull() ?: "No runs yet"
    }
}
