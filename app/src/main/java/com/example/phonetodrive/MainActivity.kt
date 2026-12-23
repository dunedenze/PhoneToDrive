package com.example.phonetodrive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.FragmentActivity
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.R as MR
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.example.phonetodrive.databinding.ActivityMainBinding

class MainActivity : FragmentActivity() {

    private lateinit var b: ActivityMainBinding

    // Autosave: changes are saved shortly after the user stops typing.
    private val handler = Handler(Looper.getMainLooper())
    private val autoSave = Runnable { saveNow() }

    private var folderUri = ""
    private var dailyTime = ""
    private var scheduledTime = ""
    private var savedMode = AfterCopy.KEEP
    private var running: WorkInfo? = null
    private var ignoreModeChange = false

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            folderUri = uri.toString()
            saveNow()
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this) // Material You colours on Android 12+
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        val s = Settings.load(this)
        folderUri = s.localFolderUri
        dailyTime = s.dailyTime
        scheduledTime = s.dailyTime
        savedMode = s.afterCopy

        // Fill the form first, then attach listeners, so filling does not trigger a save.
        b.hostInput.setText(s.host)
        b.shareInput.setText(s.share)
        b.userInput.setText(s.user)
        b.passwordInput.setText(s.password)
        b.remoteInput.setText(s.remoteFolder)
        setModeChecked(s.afterCopy)
        b.dailySwitch.isChecked = dailyTime.isNotEmpty()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Make sure the daily schedule matches the saved settings.
        Scheduler.apply(this, s)

        for (field in listOf(b.hostInput, b.shareInput, b.userInput, b.passwordInput, b.remoteInput)) {
            field.addTextChangedListener(afterTextChanged = { scheduleSave() })
        }

        b.modeGroup.setOnCheckedChangeListener { _, id ->
            if (ignoreModeChange) return@setOnCheckedChangeListener
            val mode = modeFor(id)
            if (mode == AfterCopy.KEEP) {
                savedMode = mode
                scheduleSave()
            } else {
                confirmRiskyMode(mode)
            }
        }

        b.dailySwitch.setOnCheckedChangeListener { _, checked ->
            dailyTime = when {
                !checked -> ""
                dailyTime.isEmpty() -> "02:00"
                else -> dailyTime
            }
            renderTime()
            scheduleSave()
        }
        b.timeButton.setOnClickListener { pickTime() }

        b.chooseFolderButton.setOnClickListener { pickFolder.launch(null) }
        b.findDriveButton.setOnClickListener { findDrive() }
        b.testButton.setOnClickListener { testConnection() }
        b.backupNowButton.setOnClickListener {
            if (running != null) stopBackup() else backUpNow()
        }

        // Live progress of any running backup.
        WorkManager.getInstance(this).getWorkInfosByTagLiveData(Scheduler.SYNC_TAG).observe(this) { infos ->
            running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            renderAll()
        }

        renderAll()
    }

    override fun onPause() {
        super.onPause()
        if (::b.isInitialized) saveNow() // never lose a change when leaving the app
    }

    override fun onResume() {
        super.onResume()
        if (::b.isInitialized) renderAll()
    }

    // ---- saving ----------------------------------------------------------

    private fun scheduleSave() {
        handler.removeCallbacks(autoSave)
        handler.postDelayed(autoSave, 700)
    }

    private fun saveNow() {
        handler.removeCallbacks(autoSave)
        val s = Settings(
            host = b.hostInput.text.toString().trim(),
            share = b.shareInput.text.toString().trim(),
            user = b.userInput.text.toString().trim(),
            password = b.passwordInput.text.toString(),
            remoteFolder = b.remoteInput.text.toString().trim(),
            localFolderUri = folderUri,
            afterCopy = savedMode,
            dailyTime = dailyTime,
        )
        s.save(this)
        if (s.dailyTime != scheduledTime) {
            Scheduler.apply(this, s)
            scheduledTime = s.dailyTime
        }
        renderAll()
    }

    // ---- choices that need care ------------------------------------------

    private fun modeFor(id: Int): AfterCopy = when (id) {
        b.modeDelete.id -> AfterCopy.DELETE
        b.modeMove.id -> AfterCopy.MOVE
        else -> AfterCopy.KEEP
    }

    private fun setModeChecked(mode: AfterCopy) {
        ignoreModeChange = true
        b.modeGroup.check(
            when (mode) {
                AfterCopy.KEEP -> b.modeKeep.id
                AfterCopy.MOVE -> b.modeMove.id
                AfterCopy.DELETE -> b.modeDelete.id
            }
        )
        ignoreModeChange = false
    }

    /** Delete and Move need a clear yes. Cancelling puts the previous choice back. */
    private fun confirmRiskyMode(mode: AfterCopy) {
        val title = if (mode == AfterCopy.DELETE) "Delete files from the phone?" else "Move files to a backup folder?"
        val message = if (mode == AfterCopy.DELETE) {
            "After each file is copied and checked on the drive, it will be deleted from this phone. " +
                "Files on the drive are kept. Make sure the drive folder is the one you want."
        } else {
            "After each file is copied and checked on the drive, it will be moved into a \"$BACKUP_FOLDER\" " +
                "folder on this phone."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Yes, use this") { _, _ ->
                savedMode = mode
                scheduleSave()
            }
            .setNegativeButton("Cancel") { _, _ -> setModeChecked(savedMode) }
            .setOnCancelListener { setModeChecked(savedMode) }
            .show()
    }

    private fun pickTime() {
        val parts = dailyTime.split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: 2
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(hour)
            .setMinute(minute)
            .setTitleText("Back up every day at")
            .build()
        picker.addOnPositiveButtonClickListener {
            dailyTime = String.format("%02d:%02d", picker.hour, picker.minute)
            b.dailySwitch.isChecked = true
            renderTime()
            scheduleSave()
        }
        picker.show(supportFragmentManager, "time")
    }

    private fun backUpNow() {
        if (!configured()) {
            Snackbar.make(b.root, "Find the drive and choose a folder first.", Snackbar.LENGTH_LONG).show()
            return
        }
        saveNow()
        Scheduler.runNow(this)
        Snackbar.make(b.root, "Backup started.", Snackbar.LENGTH_SHORT).show()
    }

    /** Stops after the file in progress. Nothing is left half-copied. */
    private fun stopBackup() {
        Scheduler.stop(this, running?.id)
        Snackbar.make(b.root, "Stopping after the file in progress…", Snackbar.LENGTH_LONG).show()
    }

    // ---- network actions ------------------------------------------------

    /** Checks the router, login, and share without copying anything. */
    private fun testConnection() {
        val host = b.hostInput.text.toString().trim()
        val share = b.shareInput.text.toString().trim()
        val user = b.userInput.text.toString().trim()
        val pass = b.passwordInput.text.toString()
        val remote = b.remoteInput.text.toString().trim()
        if (host.isEmpty() || share.isEmpty()) {
            showResult("Enter the router address and share name first.", ok = false)
            return
        }
        showResult("Testing the connection…", ok = true)
        Thread {
            val result = runCatching { Smb.testShare(host, share, user, pass, remote) }
            runOnUiThread {
                result.onSuccess { showResult(it, ok = true) }
                    .onFailure { showResult(Smb.explain(it), ok = false) }
            }
        }.start()
    }

    /** Fills in the router address from the Wi-Fi connection, then looks for drives on it. */
    private fun findDrive() {
        val gateway = gatewayIp()
        if (gateway == null) {
            showResult("Can't see your Wi-Fi router. Connect this phone to your home Wi-Fi and try again.", ok = false)
            return
        }
        b.hostInput.setText(gateway)
        val user = b.userInput.text.toString().trim()
        val pass = b.passwordInput.text.toString()
        showResult("Looking for drives on $gateway…", ok = true)

        Thread {
            val result = runCatching { Smb.findShares(gateway, user, pass) }
            runOnUiThread {
                result.onSuccess { shares ->
                    if (shares.isEmpty()) {
                        showResult("Connected, but no drives were found. Type the share name in by hand.", ok = false)
                    } else {
                        showResult("Found ${shares.size} drive(s). Choose one below.", ok = true)
                        showShareChooser(shares)
                    }
                }.onFailure { showResult(Smb.explain(it), ok = false) }
            }
        }.start()
    }

    private fun showShareChooser(shares: List<String>) {
        val labels = shares.map { Smb.friendlyShare(it) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Choose the drive")
            .setItems(labels) { _, i ->
                b.shareInput.setText(shares[i]) // the real name, used to connect
                showResult("Drive set to \"${labels[i]}\".", ok = true)
                saveNow()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showResult(text: String, ok: Boolean) {
        b.connectionResult.visibility = View.VISIBLE
        b.connectionResult.text = text
        b.connectionResult.setTextColor(
            MaterialColors.getColor(b.root, if (ok) MR.attr.colorPrimary else MR.attr.colorError)
        )
    }

    /** The router's address on the current Wi-Fi network, or null if there isn't one. */
    @Suppress("DEPRECATION")
    private fun gatewayIp(): String? {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val gw = wifi.dhcpInfo?.gateway ?: return null
        if (gw == 0) return null
        return "${gw and 0xff}.${(gw shr 8) and 0xff}.${(gw shr 16) and 0xff}.${(gw shr 24) and 0xff}"
    }

    // ---- drawing the screen ----------------------------------------------

    private fun configured(): Boolean =
        b.hostInput.text.toString().isNotBlank() &&
            b.shareInput.text.toString().isNotBlank() &&
            folderUri.isNotEmpty()

    private fun renderAll() {
        if (!::b.isInitialized) return
        renderStatus()
        renderTime()
        renderFolder()
        renderHistory()
    }

    private fun renderStatus() {
        val r = running
        val last = Settings.history(this).firstOrNull()

        if (r != null) {
            val p = r.progress
            val done = p.getInt("done", 0)
            val total = p.getInt("total", 0)
            val current = p.getString("current") ?: ""
            setStatusCard(
                title = "Backing up…",
                detail = if (total > 0) "$done of $total files · $current" else "Looking for files…",
                container = MR.attr.colorSecondaryContainer,
                onContainer = MR.attr.colorOnSecondaryContainer,
            )
            b.progressBar.visibility = View.VISIBLE
            b.progressBar.isIndeterminate = total == 0
            if (total > 0) {
                b.progressBar.max = total
                b.progressBar.setProgressCompat(done, true)
            }
            b.backupNowButton.isEnabled = true
            b.backupNowButton.text = "Stop"
            return
        }

        b.progressBar.visibility = View.GONE
        b.backupNowButton.isEnabled = true
        b.backupNowButton.text = "Back up now"

        when {
            !configured() -> setStatusCard(
                "Set up to start",
                "Find your drive (step 1) and choose a folder (step 2).",
                MR.attr.colorSurfaceVariant, MR.attr.colorOnSurfaceVariant,
            )
            last == null -> setStatusCard(
                "Ready",
                "Press Back up now to run your first backup.",
                MR.attr.colorPrimaryContainer, MR.attr.colorOnPrimaryContainer,
            )
            last.startsWith("Failed") || last.startsWith("Not set") || last.contains("failed") -> setStatusCard(
                "The last backup had problems",
                last,
                MR.attr.colorErrorContainer, MR.attr.colorOnErrorContainer,
            )
            else -> setStatusCard(
                "Ready",
                "Last backup: $last",
                MR.attr.colorPrimaryContainer, MR.attr.colorOnPrimaryContainer,
            )
        }
    }

    private fun setStatusCard(title: String, detail: String, container: Int, onContainer: Int) {
        b.statusCard.setCardBackgroundColor(MaterialColors.getColor(b.root, container))
        val text = MaterialColors.getColor(b.root, onContainer)
        b.statusTitle.text = title
        b.statusTitle.setTextColor(text)
        b.statusDetail.text = detail
        b.statusDetail.setTextColor(text)
    }

    private fun renderTime() {
        b.timeButton.text = if (dailyTime.isEmpty()) "Daily backup is off" else "Every day at $dailyTime"
        b.timeButton.isEnabled = dailyTime.isNotEmpty()
    }

    private fun renderFolder() {
        b.folderText.text = folderLabel(folderUri)
    }

    /** "primary:DCIM/Camera" shows as "Phone storage › DCIM/Camera". */
    private fun folderLabel(uri: String): String {
        if (uri.isEmpty()) return "No folder chosen"
        val docId = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(uri)) }.getOrNull()
            ?: return "Folder chosen"
        val volume = docId.substringBefore(':')
        val path = docId.substringAfter(':', "")
        val where = if (volume == "primary") "Phone storage" else "SD card"
        return if (path.isEmpty()) where else "$where › $path"
    }

    private fun renderHistory() {
        b.historyList.removeAllViews()
        val items = Settings.history(this)
        if (items.isEmpty()) {
            b.historyList.addView(rowText("No runs yet."))
            return
        }
        for (item in items) {
            val row = rowText(item)
            row.setOnClickListener {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Run details")
                    .setMessage(item)
                    .setPositiveButton("OK", null)
                    .show()
            }
            b.historyList.addView(row)
        }
    }

    private fun rowText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setPadding(0, 16, 0, 16)
        setTextColor(MaterialColors.getColor(b.root, MR.attr.colorOnSurface))
    }

    private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
