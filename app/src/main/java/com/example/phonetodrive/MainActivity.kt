package com.example.phonetodrive

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.WorkInfo
import androidx.work.WorkManager

class MainActivity : ComponentActivity() {

    private lateinit var root: LinearLayout
    private lateinit var hostField: EditText
    private lateinit var shareField: EditText
    private lateinit var userField: EditText
    private lateinit var passField: EditText
    private lateinit var remoteField: EditText
    private lateinit var timeField: EditText
    private lateinit var folderLabel: TextView
    private lateinit var statusView: TextView
    private lateinit var progressView: TextView
    private lateinit var historyView: TextView
    private lateinit var modeGroup: RadioGroup
    private var folderUri = ""

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            folderUri = uri.toString()
            folderLabel.text = folderText()
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = Settings.load(this)
        folderUri = s.localFolderUri
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) // so run results can show as notifications
        }

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
        }
        setContentView(ScrollView(this).apply { addView(root) })

        root.addText("USB drive on the router", bold = true)
        hostField = root.addField("Router address (filled in by Find drive, or type e.g. 192.168.1.1)", s.host)
        shareField = root.addField("Share name of the USB drive", s.share)
        root.addButton("Find drive") { findDrive() }
        userField = root.addField("Username (leave blank if the router doesn't ask for one)", s.user)
        passField = root.addField(
            "Password (leave blank if the router doesn't ask for one)",
            s.password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        )
        remoteField = root.addField("Folder on the drive (optional, e.g. Phone)", s.remoteFolder)
        root.addButton("Test connection") { testConnection() }

        root.addText("Phone folder to back up", bold = true)
        folderLabel = root.addText(folderText())
        root.addButton("Choose folder") { pickFolder.launch(null) }

        root.addText("After a file is backed up", bold = true)
        modeGroup = RadioGroup(this)
        listOf(
            AfterCopy.KEEP to "Keep it on the phone",
            AfterCopy.DELETE to "Delete it from the phone",
            AfterCopy.MOVE to "Move it to a \"$BACKUP_FOLDER\" folder",
        ).forEach { (mode, label) ->
            modeGroup.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                tag = mode.name
                isChecked = mode == s.afterCopy
            })
        }
        root.addView(modeGroup)

        timeField = root.addField(
            "Run every day at (24-hour time, e.g. 02:00; leave blank to only use Run now)",
            s.dailyTime,
        )

        root.addButton("Save and schedule") {
            if (save() != null) statusView.text = "Saved. " + Settings.lastStatus(this)
        }
        root.addButton("Run now") {
            if (save() == null) return@addButton
            Scheduler.runNow(this)
            statusView.text = "Started. Progress appears below."
        }

        root.addText("Progress", bold = true)
        progressView = root.addText("")

        root.addText("Last run", bold = true)
        statusView = root.addText(Settings.lastStatus(this))

        root.addText("Run history (newest first)", bold = true)
        historyView = root.addText(historyText())

        // Shows live progress of any running backup.
        WorkManager.getInstance(this).getWorkInfosByTagLiveData(Scheduler.SYNC_TAG).observe(this) { infos ->
            val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            progressView.text = if (running == null) {
                "Not running."
            } else {
                val p = running.progress
                "Backed up ${p.getInt("done", 0)} of ${p.getInt("total", 0)}. Now: ${p.getString("current") ?: ""}"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::statusView.isInitialized) {
            statusView.text = Settings.lastStatus(this)
            historyView.text = historyText()
        }
    }

    private fun historyText(): String =
        Settings.history(this).ifEmpty { listOf("No runs yet") }.joinToString("\n")

    /** Checks the router, login, and share without copying anything. */
    private fun testConnection() {
        val host = hostField.text.toString().trim()
        val share = shareField.text.toString().trim()
        val user = userField.text.toString().trim()
        val pass = passField.text.toString()
        val remote = remoteField.text.toString().trim()
        if (host.isEmpty() || share.isEmpty()) {
            statusView.text = "Fill in the router address and share name first."
            return
        }
        statusView.text = "Testing the connection…"
        Thread {
            val result = runCatching { Smb.testShare(host, share, user, pass, remote) }
            runOnUiThread {
                statusView.text = result.getOrElse { "Test failed: ${it.message ?: it.javaClass.simpleName}" }
            }
        }.start()
    }

    /** Fills in the router address from the Wi-Fi connection, then looks for drives on it. */
    private fun findDrive() {
        val gateway = gatewayIp()
        if (gateway == null) {
            statusView.text = "Can't see your Wi-Fi router. Connect this phone to your home Wi-Fi and try again."
            return
        }
        hostField.setText(gateway)
        val user = userField.text.toString().trim()
        val pass = passField.text.toString()
        statusView.text = "Looking for drives on $gateway…"

        Thread {
            val result = runCatching { Smb.findShares(gateway, user, pass) }
            runOnUiThread {
                result.onSuccess { shares ->
                    if (shares.isEmpty()) {
                        statusView.text = "Connected to the router, but found no drives. Type the share name in by hand."
                    } else {
                        showShareChooser(shares)
                    }
                }.onFailure { e ->
                    statusView.text = "Couldn't connect to $gateway (${e.message ?: e.javaClass.simpleName}). " +
                        "If the router asks for a login, type the username and password, then tap Find drive again."
                }
            }
        }.start()
    }

    private fun showShareChooser(shares: List<String>) {
        AlertDialog.Builder(this)
            .setTitle("Choose the drive")
            .setItems(shares.toTypedArray()) { _, i ->
                shareField.setText(shares[i])
                statusView.text = "Drive set to \"${shares[i]}\". Tap Save and schedule."
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** The router's address on the current Wi-Fi network, or null if there isn't one. */
    @Suppress("DEPRECATION")
    private fun gatewayIp(): String? {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val gw = wifi.dhcpInfo?.gateway ?: return null
        if (gw == 0) return null
        return "${gw and 0xff}.${(gw shr 8) and 0xff}.${(gw shr 16) and 0xff}.${(gw shr 24) and 0xff}"
    }

    private fun folderText(): String =
        if (folderUri.isEmpty()) "No folder chosen"
        else "Folder: " + (Uri.parse(folderUri).lastPathSegment ?: folderUri)

    /** Saves the form and reschedules. Returns null, and shows a message, if the time is not valid. */
    private fun save(): Settings? {
        val time = timeField.text.toString().trim()
        if (time.isNotEmpty() && Scheduler.parseTime(time) == null) {
            statusView.text = "The daily time must look like 02:00 (24-hour clock), or be left blank."
            return null
        }
        val mode = (modeGroup.findViewById<RadioButton>(modeGroup.checkedRadioButtonId)?.tag as? String)
            ?.let { AfterCopy.valueOf(it) } ?: AfterCopy.KEEP
        val s = Settings(
            host = hostField.text.toString().trim(),
            share = shareField.text.toString().trim(),
            user = userField.text.toString().trim(),
            password = passField.text.toString(),
            remoteFolder = remoteField.text.toString().trim(),
            localFolderUri = folderUri,
            afterCopy = mode,
            dailyTime = time,
        )
        s.save(this)
        Scheduler.apply(this, s)
        return s
    }

    private fun LinearLayout.addText(label: String, bold: Boolean = false): TextView {
        val tv = TextView(context).apply {
            text = label
            textSize = if (bold) 18f else 15f
            setPadding(0, 36, 0, 12)
        }
        addView(tv)
        return tv
    }

    private fun LinearLayout.addField(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        addText(label)
        val field = EditText(context).apply {
            setText(value)
            inputType = type
        }
        addView(field)
        return field
    }

    private fun LinearLayout.addButton(label: String, onClick: () -> Unit): Button {
        val b = Button(context).apply {
            text = label
            setOnClickListener { onClick() }
        }
        addView(b)
        return b
    }
}
