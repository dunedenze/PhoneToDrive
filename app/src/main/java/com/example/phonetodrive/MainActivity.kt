package com.example.phonetodrive

import android.Manifest
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.FragmentActivity
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.phonetodrive.databinding.ActivityMainBinding
import com.example.phonetodrive.databinding.DialogFolderBinding
import com.example.phonetodrive.databinding.ItemFolderBinding
import com.google.android.material.R as MR
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.smbj.share.DiskShare

class MainActivity : FragmentActivity() {

    private lateinit var b: ActivityMainBinding

    // Autosave: connection changes are saved shortly after the user stops typing.
    private val handler = Handler(Looper.getMainLooper())
    private val autoSave = Runnable { saveConnection() }

    private var chargingOnly = false
    private var running: WorkInfo? = null
    private var restoring = false

    /** Set before opening the folder picker; called with the chosen folder's URI. */
    private var pendingPick: ((String) -> Unit)? = null

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val pick = pendingPick
        pendingPick = null
        if (uri != null && pick != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            pick(uri.toString())
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        val s = Settings.load(this)
        b.hostInput.setText(s.host)
        b.shareInput.setText(s.share)
        b.userInput.setText(s.user)
        b.passwordInput.setText(s.password)
        chargingOnly = s.chargingOnly
        b.chargingSwitch.isChecked = chargingOnly
        if (s.passwordUnreadable) {
            showResult("Your saved router password couldn't be read. Type it in again, then press Test connection.", ok = false)
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Watch typing in the connection fields. Changing them means the last test no longer applies.
        for (field in listOf(b.hostInput, b.shareInput, b.userInput, b.passwordInput)) {
            field.addTextChangedListener(afterTextChanged = {
                Settings.setConnectionState(this, "")
                scheduleSave()
            })
        }

        b.findDriveButton.setOnClickListener { findDrive() }
        b.testButton.setOnClickListener { testConnection() }
        b.addFolderButton.setOnClickListener { openFolderDialog(null) }
        b.restoreButton.setOnClickListener { startRestore() }
        b.hideChecklistButton.setOnClickListener {
            Settings.hideChecklist(this)
            renderAll()
        }
        b.chargingSwitch.setOnCheckedChangeListener { _, checked ->
            chargingOnly = checked
            saveConnection()
            Scheduler.applyAll(this) // re-apply schedules with the new charging rule
        }
        b.backupNowButton.setOnClickListener {
            if (running != null) stopBackup() else backUpNow()
        }

        val wm = WorkManager.getInstance(this)
        wm.getWorkInfosByTagLiveData(Scheduler.SYNC_TAG).observe(this) { infos ->
            running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            renderAll()
        }
        wm.getWorkInfosByTagLiveData(Scheduler.RESTORE_TAG).observe(this) { infos ->
            restoring = infos.any { it.state == WorkInfo.State.RUNNING }
            renderAll()
        }

        Scheduler.applyAll(this)
        renderAll()
    }

    override fun onPause() {
        super.onPause()
        if (::b.isInitialized) {
            handler.removeCallbacks(autoSave)
            saveConnection() // never lose a change when leaving the app
        }
    }

    override fun onResume() {
        super.onResume()
        if (::b.isInitialized) renderAll()
    }

    // ---- saving -------------------------------------------------------------

    private fun scheduleSave() {
        handler.removeCallbacks(autoSave)
        handler.postDelayed(autoSave, 700)
    }

    private fun currentConnection() = Settings(
        host = b.hostInput.text.toString().trim(),
        share = b.shareInput.text.toString().trim(),
        user = b.userInput.text.toString().trim(),
        password = b.passwordInput.text.toString(),
        chargingOnly = chargingOnly,
    )

    private fun saveConnection() {
        handler.removeCallbacks(autoSave)
        if (!currentConnection().save(this)) {
            showResult("Couldn't store the password securely on this phone, so it was not saved. Try again or restart the phone.", ok = false)
        }
        renderAll()
    }

    // ---- folders ------------------------------------------------------------

    /** Opens the editor for a new folder (job == null) or an existing one. */
    private fun openFolderDialog(existing: FolderJob?) {
        val d = DialogFolderBinding.inflate(layoutInflater)
        val isNew = existing == null
        var uri = existing?.localUri ?: ""
        var time = existing?.time?.takeIf { it.isNotEmpty() } ?: "02:00"
        val original = existing?.afterCopy ?: AfterCopy.KEEP
        var schedule = existing?.schedule ?: Schedules.OFF
        var monthDay = existing?.monthDay ?: 1
        val dayChips = listOf(
            d.chipMon to 1, d.chipTue to 2, d.chipWed to 3, d.chipThu to 4,
            d.chipFri to 5, d.chipSat to 6, d.chipSun to 7,
        )

        d.folderLabel.text = Folders.label(uri)
        d.remoteInput.setText(existing?.remoteFolder ?: "")
        d.maxInput.setText(existing?.maxMb?.takeIf { it > 0 }?.toString() ?: "")
        d.enabledSwitch.isChecked = existing?.enabled ?: true
        d.radioSchedOff.isChecked = schedule == Schedules.OFF
        d.radioSchedDaily.isChecked = schedule == Schedules.DAILY
        d.radioSchedWeekly.isChecked = schedule == Schedules.WEEKLY
        d.radioSchedMonthly.isChecked = schedule == Schedules.MONTHLY
        d.monthInput.setText(existing?.takeIf { it.schedule == Schedules.MONTHLY }?.monthDay?.toString() ?: "")
        dayChips.forEach { (chip, n) -> chip.isChecked = existing?.days?.contains(n) ?: false }
        d.typePhotos.isChecked = existing?.types?.contains("PHOTOS") ?: false
        d.typeVideos.isChecked = existing?.types?.contains("VIDEOS") ?: false
        d.typeAudio.isChecked = existing?.types?.contains("AUDIO") ?: false
        d.typeDocs.isChecked = existing?.types?.contains("DOCUMENTS") ?: false
        d.typeOther.isChecked = existing?.types?.contains("OTHER") ?: false
        d.radioKeep.isChecked = original == AfterCopy.KEEP
        d.radioMove.isChecked = original == AfterCopy.MOVE
        d.radioDelete.isChecked = original == AfterCopy.DELETE
        d.deleteFolderButton.visibility = if (isNew) View.GONE else View.VISIBLE

        fun renderSchedule() {
            d.timeButton.text = "Time: $time"
            d.timeButton.isEnabled = schedule != Schedules.OFF
            d.daysGroup.visibility = if (schedule == Schedules.WEEKLY) View.VISIBLE else View.GONE
            d.monthLayout.visibility = if (schedule == Schedules.MONTHLY) View.VISIBLE else View.GONE
        }
        renderSchedule()
        d.scheduleGroup.setOnCheckedChangeListener { _, id ->
            schedule = when (id) {
                d.radioSchedDaily.id -> Schedules.DAILY
                d.radioSchedWeekly.id -> Schedules.WEEKLY
                d.radioSchedMonthly.id -> Schedules.MONTHLY
                else -> Schedules.OFF
            }
            renderSchedule()
        }

        d.chooseFolderButton.setOnClickListener {
            pendingPick = { picked ->
                uri = picked
                d.folderLabel.text = Folders.label(picked)
            }
            pickFolder.launch(null)
        }

        d.timeButton.setOnClickListener {
            val parts = time.split(":")
            val picker = MaterialTimePicker.Builder()
                .setTimeFormat(TimeFormat.CLOCK_24H)
                .setHour(parts.getOrNull(0)?.toIntOrNull() ?: 2)
                .setMinute(parts.getOrNull(1)?.toIntOrNull() ?: 0)
                .setTitleText("Back up every day at")
                .build()
            picker.addOnPositiveButtonClickListener {
                time = String.format("%02d:%02d", picker.hour, picker.minute)
                renderSchedule()
            }
            picker.show(supportFragmentManager, "folder_time")
        }

        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (isNew) "Add a folder" else "Folder settings")
            .setView(d.root)
            .setPositiveButton("Save", null) // set below so an invalid entry keeps the dialog open
            .setNegativeButton("Cancel", null)
            .create()

        fun build(): FolderJob {
            val types = buildSet {
                if (d.typePhotos.isChecked) add("PHOTOS")
                if (d.typeVideos.isChecked) add("VIDEOS")
                if (d.typeAudio.isChecked) add("AUDIO")
                if (d.typeDocs.isChecked) add("DOCUMENTS")
                if (d.typeOther.isChecked) add("OTHER")
            }
            val mode = when {
                d.radioMove.isChecked -> AfterCopy.MOVE
                d.radioDelete.isChecked -> AfterCopy.DELETE
                else -> AfterCopy.KEEP
            }
            val days = dayChips.filter { it.first.isChecked }.map { it.second }.toSet()
            return FolderJob(
                id = existing?.id ?: Folders.newId(),
                localUri = uri,
                remoteFolder = d.remoteInput.text.toString().trim(),
                afterCopy = mode,
                schedule = schedule,
                time = if (schedule == Schedules.OFF) "" else time,
                days = days,
                monthDay = d.monthInput.text.toString().trim().toIntOrNull() ?: monthDay,
                types = types,
                maxMb = d.maxInput.text.toString().trim().toLongOrNull() ?: 0L,
                enabled = d.enabledSwitch.isChecked,
            )
        }

        fun commit(job: FolderJob) {
            Folders.upsert(this, job)
            Scheduler.apply(this, job, chargingOnly)
            renderAll()
            dialog.dismiss()
        }

        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                if (uri.isEmpty()) {
                    Toast.makeText(this, "Choose the phone folder first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (schedule == Schedules.WEEKLY && dayChips.none { it.first.isChecked }) {
                    Toast.makeText(this, "Choose at least one day of the week.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (schedule == Schedules.MONTHLY && (d.monthInput.text.toString().toIntOrNull() ?: 0) !in 1..31) {
                    Toast.makeText(this, "Enter a day of the month from 1 to 31.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val job = build()
                // Delete and Move need a clear yes, and only when they are newly chosen.
                if (job.afterCopy != AfterCopy.KEEP && job.afterCopy != original) {
                    confirmRiskyMode(job.afterCopy) { commit(job) }
                } else {
                    commit(job)
                }
            }
        }

        d.deleteFolderButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Remove this folder?")
                .setMessage("It will no longer be backed up. Its files stay on your phone and on the drive.")
                .setPositiveButton("Remove") { _, _ ->
                    existing?.let {
                        Folders.delete(this, it.id)
                        Scheduler.cancelFolder(this, it.id)
                    }
                    renderAll()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        dialog.show()
    }

    /** Explains Delete or Move before they are used. [onYes] runs only on a clear yes. */
    private fun confirmRiskyMode(mode: AfterCopy, onYes: () -> Unit) {
        val title = if (mode == AfterCopy.DELETE) "Delete files from the phone?" else "Move files to a backup folder?"
        val message = if (mode == AfterCopy.DELETE) {
            "After each file is copied and checked on the drive, it will be deleted from this phone. " +
                "The copy on the drive is kept."
        } else {
            "After each file is copied and checked on the drive, it will be moved into a \"$BACKUP_FOLDER\" " +
                "folder on this phone."
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Yes, use this") { _, _ -> onYes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun renderFolders() {
        b.folderList.removeAllViews()
        val jobs = Folders.load(this)
        if (jobs.isEmpty()) {
            b.folderList.addView(bodyText(getString(R.string.no_folders)))
            return
        }
        for (job in jobs) {
            val row = ItemFolderBinding.inflate(layoutInflater, b.folderList, false)
            row.folderTitle.text = Folders.label(job.localUri)
            row.folderSummary.text = (if (job.enabled) "" else "Paused · ") + job.summary()
            row.folderCard.setOnClickListener { openFolderDialog(job) }
            b.folderList.addView(row.root)
        }
    }

    // ---- backing up and restoring -------------------------------------------

    private fun backUpNow() {
        val conn = currentConnection()
        if (!conn.configured) {
            Snackbar.make(b.root, "Set up the router first (see Router and drive).", Snackbar.LENGTH_LONG).show()
            return
        }
        if (Folders.load(this).none { it.enabled && it.localUri.isNotEmpty() }) {
            Snackbar.make(b.root, "Add a folder to back up first.", Snackbar.LENGTH_LONG).show()
            return
        }
        saveConnection()
        Scheduler.runNow(this)
        Snackbar.make(b.root, "Backup started.", Snackbar.LENGTH_SHORT).show()
    }

    /** Stops after the file in progress. Nothing is left half-copied. */
    private fun stopBackup() {
        Scheduler.stop(this, running?.id)
        Snackbar.make(b.root, "Stopping after the file in progress…", Snackbar.LENGTH_LONG).show()
    }

    /** Starts by choosing a folder on the drive, then a folder on the phone to copy it into. */
    private fun startRestore() {
        if (!currentConnection().configured) {
            Snackbar.make(b.root, "Set up the router first (see Router and drive).", Snackbar.LENGTH_LONG).show()
            return
        }
        saveConnection()
        browseDrive("")
    }

    private fun browseDrive(path: String) {
        val conn = currentConnection()
        showResult("Looking at the drive…", ok = true)
        Thread {
            val result = runCatching {
                Smb.withSession(conn.host, conn.user, conn.password) { session ->
                    val share = session.connectShare(conn.share) as DiskShare
                    share.list(path)
                        .filter { isDirectory(it.fileAttributes) && it.fileName != "." && it.fileName != ".." }
                        .map { it.fileName }
                        .sorted()
                }
            }
            runOnUiThread {
                result.onSuccess { names ->
                    showResult("", ok = true)
                    showBrowser(path, names)
                }.onFailure { showResult(Smb.explain(it), ok = false) }
            }
        }.start()
    }

    private fun isDirectory(attributes: Long): Boolean =
        (attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L

    private fun showBrowser(path: String, names: List<String>) {
        val hasUp = path.isNotEmpty()
        val items = buildList {
            if (hasUp) add("⬆  Up one level")
            names.forEach { add("📁  $it") }
            if (isEmpty()) add("(no folders here)")
        }.toTypedArray()
        val title = if (path.isEmpty()) "Drive: choose a folder" else "Drive: $path"

        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setItems(items) { _, i ->
                when {
                    hasUp && i == 0 -> browseDrive(path.substringBeforeLast('\\', ""))
                    else -> {
                        val index = if (hasUp) i - 1 else i
                        names.getOrNull(index)?.let { name ->
                            browseDrive(if (path.isEmpty()) name else "$path\\$name")
                        }
                    }
                }
            }
            .setPositiveButton("Restore this folder") { _, _ -> chooseRestoreDestination(path) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseRestoreDestination(remotePath: String) {
        Toast.makeText(this, "Now choose where on your phone to put the files.", Toast.LENGTH_LONG).show()
        pendingPick = { localUri ->
            Scheduler.restore(this, remotePath, localUri)
            Snackbar.make(b.root, "Restore started. Existing files are skipped.", Snackbar.LENGTH_LONG).show()
        }
        pickFolder.launch(null)
    }

    // ---- router connection ---------------------------------------------------

    /** Checks the router, login, and share without copying anything. */
    private fun testConnection() {
        val conn = currentConnection()
        if (conn.host.isEmpty() || conn.share.isEmpty()) {
            Settings.setConnectionState(this, "fail")
            showResult("Enter the router address and drive name first.", ok = false)
            renderConnection()
            return
        }
        showResult("Testing the connection…", ok = true)
        Thread {
            val result = runCatching { Smb.testShare(conn.host, conn.share, conn.user, conn.password, "") }
            runOnUiThread {
                result.onSuccess {
                    Settings.setConnectionState(this, "ok")
                    showResult(it, ok = true)
                }.onFailure {
                    Settings.setConnectionState(this, "fail")
                    showResult(Smb.explain(it), ok = false)
                }
                renderConnection()
            }
        }.start()
    }

    /** Fills in the router address from the Wi-Fi connection, then looks for drives on it. */
    private fun findDrive() {
        val gateway = gatewayIp()
        if (gateway == null) {
            Settings.setConnectionState(this, "fail")
            showResult("Can't see your Wi-Fi router. Connect this phone to your home Wi-Fi and try again.", ok = false)
            renderConnection()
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
                        Settings.setConnectionState(this, "fail")
                        showResult("Connected, but no drives were found. Type the drive name in by hand.", ok = false)
                    } else {
                        Settings.setConnectionState(this, "ok")
                        showResult("Found ${shares.size} drive(s). Choose one.", ok = true)
                        showShareChooser(shares)
                    }
                }.onFailure {
                    Settings.setConnectionState(this, "fail")
                    showResult(Smb.explain(it), ok = false)
                }
                renderConnection()
            }
        }.start()
    }

    private fun showShareChooser(shares: List<String>) {
        val labels = shares.map { Smb.friendlyShare(it) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Choose the drive")
            .setItems(labels) { _, i ->
                b.shareInput.setText(shares[i]) // the real name, used to connect
                Settings.setConnectionState(this, "ok")
                showResult("Drive set to \"${labels[i]}\".", ok = true)
                saveConnection()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showResult(text: String, ok: Boolean) {
        b.connectionResult.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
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

    // ---- drawing the screen ---------------------------------------------------

    private fun renderAll() {
        if (!::b.isInitialized) return
        renderConnection()
        renderStatus()
        renderFolders()
        renderChecklist()
        renderHistory()
    }

    /** Green when the last test passed, red when it failed, grey when it hasn't been tried. */
    private fun renderConnection() {
        when (Settings.connectionState(this)) {
            "ok" -> {
                b.connDot.setBackgroundResource(R.drawable.dot_green)
                b.connText.text = "Connected to the router."
            }
            "fail" -> {
                b.connDot.setBackgroundResource(R.drawable.dot_red)
                b.connText.text = "Not connected. See the message below the buttons."
            }
            else -> {
                b.connDot.setBackgroundResource(R.drawable.dot_grey)
                b.connText.text = "Not tested yet. Tap Test connection."
            }
        }
    }

    private fun renderStatus() {
        val r = running
        if (r != null && r.progress.getBoolean("waiting", false)) {
            setStatusCard(
                title = "Waiting for the previous backup to finish…",
                detail = "It is finishing its current file. This one starts automatically.",
                container = MR.attr.colorSecondaryContainer,
                onContainer = MR.attr.colorOnSecondaryContainer,
            )
            b.progressBar.visibility = View.VISIBLE
            b.progressBar.isIndeterminate = true
            b.backupNowButton.isEnabled = true
            b.backupNowButton.text = getString(R.string.stop_backup)
            return
        }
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
            b.backupNowButton.text = getString(R.string.stop_backup)
            return
        }

        b.progressBar.visibility = View.GONE
        b.backupNowButton.text = getString(R.string.back_up_now)

        if (restoring) {
            setStatusCard(
                "Restoring files…",
                "Copying from the drive to your phone. Files already on the phone are skipped.",
                MR.attr.colorSecondaryContainer, MR.attr.colorOnSecondaryContainer,
            )
            b.backupNowButton.isEnabled = false
            return
        }
        b.backupNowButton.isEnabled = true

        val jobs = Folders.load(this)
        val last = Settings.lastStatus(this)
        val schedule = nextBackupText(jobs)?.let { "  $it" } ?: ""

        when {
            !currentConnection().configured -> setStatusCard(
                "Set up to start",
                "Enter the router details (step 1).",
                MR.attr.colorSurfaceVariant, MR.attr.colorOnSurfaceVariant,
            )
            jobs.none { it.localUri.isNotEmpty() } -> setStatusCard(
                "Add a folder",
                "Choose a phone folder to back up.",
                MR.attr.colorSurfaceVariant, MR.attr.colorOnSurfaceVariant,
            )
            last != "No runs yet" && isProblem(last) -> setStatusCard(
                "The last run had problems",
                last.substringAfter(": ") + schedule,
                MR.attr.colorErrorContainer, MR.attr.colorOnErrorContainer,
            )
            else -> setStatusCard(
                "Ready",
                if (last == "No runs yet") "Press Back up now to run your first backup.$schedule"
                else "Last run: ${last.substringAfter(": ")}$schedule",
                MR.attr.colorPrimaryContainer, MR.attr.colorOnPrimaryContainer,
            )
        }
    }

    /** "Next scheduled backup: Mon 29 Dec, 02:00", from the earliest enabled schedule. */
    private fun nextBackupText(jobs: List<FolderJob>): String? {
        val now = java.time.ZonedDateTime.now()
        val next = jobs.filter { it.enabled }.mapNotNull { Schedules.nextRun(it, now) }.minOrNull() ?: return null
        return "Next scheduled backup: " + next.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", java.util.Locale.ENGLISH))
    }

    private fun isProblem(text: String): Boolean {
        val s = text.substringAfter(": ")
        return s.startsWith("Failed") || s.startsWith("Restore failed") || s.contains("failed") ||
            s.startsWith("Not set up")
    }

    private fun setStatusCard(title: String, detail: String, container: Int, onContainer: Int) {
        b.statusCard.setCardBackgroundColor(MaterialColors.getColor(b.root, container))
        val text = MaterialColors.getColor(b.root, onContainer)
        b.statusTitle.text = title
        b.statusTitle.setTextColor(text)
        b.statusDetail.text = detail
        b.statusDetail.setTextColor(text)
    }

    /** Three steps for a new user. Hidden when all are done or when dismissed. */
    private fun renderChecklist() {
        val connected = Settings.connectionState(this) == "ok"
        val hasFolder = Folders.load(this).any { it.localUri.isNotEmpty() }
        val ran = Settings.history(this).isNotEmpty()
        val allDone = connected && hasFolder && ran
        b.checklistCard.visibility = if (Settings.checklistHidden(this) || allDone) View.GONE else View.VISIBLE
        fun mark(done: Boolean) = if (done) "✓" else "○"
        b.checklistText.text = listOf(
            "${mark(connected)}  1. Test the router connection",
            "${mark(hasFolder)}  2. Add a phone folder",
            "${mark(ran)}  3. Press Back up now once to check it works",
        ).joinToString("\n")
    }

    private fun renderHistory() {
        b.historyList.removeAllViews()
        val items = Settings.history(this)
        if (items.isEmpty()) {
            b.historyList.addView(bodyText(getString(R.string.no_runs)))
            return
        }
        for (item in items) {
            val row = bodyText(item)
            row.setPadding(0, 16, 0, 16)
            row.minHeight = (48 * resources.displayMetrics.density).toInt()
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

    private fun bodyText(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTextColor(MaterialColors.getColor(b.root, MR.attr.colorOnSurface))
    }
}
