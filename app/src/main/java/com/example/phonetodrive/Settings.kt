package com.example.phonetodrive

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Name of the folder used by the "Move" option. */
const val BACKUP_FOLDER = "backed up"

enum class AfterCopy { KEEP, DELETE, MOVE }

/** Connection to the router and general options. Folders are kept in [Folders]. */
data class Settings(
    val host: String = "",
    val share: String = "",
    val user: String = "",
    val password: String = "",
    /** Scheduled backups wait until the phone is charging. "Back up now" ignores this. */
    val chargingOnly: Boolean = false,
    /** True when a saved password exists but could not be decrypted. The user must type it again. */
    val passwordUnreadable: Boolean = false,
) {
    val configured: Boolean get() = host.isNotBlank() && share.isNotBlank()

    /**
     * Saves everything. Returns false, and saves nothing, if the password can't be stored
     * securely and read back. The previously saved password is then kept.
     */
    fun save(ctx: Context): Boolean {
        val enc = try {
            if (password.isEmpty()) "" else SecureStore.encrypt(password)
        } catch (e: Exception) {
            return false
        }
        prefs(ctx).edit()
            .putString("host", host)
            .putString("share", share)
            .putString("user", user)
            .putString("passwordEnc", enc)
            .remove("password") // plain-text copy from older versions
            .putBoolean("chargingOnly", chargingOnly)
            .apply()
        return true
    }

    companion object {
        private const val HISTORY_LIMIT = 10

        private fun prefs(ctx: Context) =
            ctx.getSharedPreferences("phone_to_drive", Context.MODE_PRIVATE)

        fun load(ctx: Context): Settings {
            val p = prefs(ctx)
            val enc = p.getString("passwordEnc", "") ?: ""
            var unreadable = false
            val password = if (enc.isNotEmpty()) {
                // Never fall back to an empty password silently: that would send a bad login.
                runCatching { SecureStore.decrypt(enc) }.getOrElse { unreadable = true; "" }
            } else {
                p.getString("password", "") ?: ""
            }
            val s = Settings(
                host = p.getString("host", "") ?: "",
                share = p.getString("share", "") ?: "",
                user = p.getString("user", "") ?: "",
                password = password,
                chargingOnly = p.getBoolean("chargingOnly", false),
                passwordUnreadable = unreadable,
            )
            // Move an older plain-text password into encrypted storage. Never overwrite an unreadable one.
            if (p.contains("password") && !unreadable) s.save(ctx)
            return s
        }

        /** Connection state from the last Test or Find: "ok", "fail", or "" (not tried). */
        fun connectionState(ctx: Context): String = prefs(ctx).getString("connState", "") ?: ""

        fun setConnectionState(ctx: Context, state: String) {
            prefs(ctx).edit().putString("connState", state).apply()
        }

        fun checklistHidden(ctx: Context): Boolean = prefs(ctx).getBoolean("checklistHidden", false)

        fun hideChecklist(ctx: Context) {
            prefs(ctx).edit().putBoolean("checklistHidden", true).apply()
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

        /** Keys used by version 2 and earlier, for folders that were saved there. */
        internal fun legacyFolderPrefs(ctx: Context) = prefs(ctx)
    }
}
