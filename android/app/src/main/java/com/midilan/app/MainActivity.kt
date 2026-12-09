package com.midilan.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity(), MidiStreamService.Listener {

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var midiLed: TextView
    private lateinit var statusBadge: TextView
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var discoverBtn: Button
    private lateinit var streamBtn: Button
    private lateinit var backgroundStatusText: TextView
    private lateinit var batteryOptBtn: Button
    private lateinit var usbStatusDot: View
    private lateinit var usbDeviceText: TextView
    private lateinit var refreshUsbBtn: Button
    private lateinit var transposeDownBtn: Button
    private lateinit var transposeUpBtn: Button
    private lateinit var transposeText: TextView
    private lateinit var sustainBtn: Button
    private lateinit var panicBtn: Button
    private lateinit var guideBtn: Button
    private lateinit var donateBtn: Button
    private lateinit var pianoView: PianoKeyboardView
    private lateinit var octDownBtn: Button
    private lateinit var octUpBtn: Button
    private lateinit var octText: TextView
    private lateinit var velLabel: TextView
    private lateinit var velSeek: SeekBar
    private lateinit var packetCountText: TextView
    private lateinit var clearLogBtn: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    private var keyVelocity = 100
    private var currentTranspose = 0
    private var isCurrentlyStreaming = false
    private var lastRenderedLogCount = -1
    private var lastRenderedLogTail: String? = null

    private val ledOffRunnable = Runnable {
        midiLed.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
        midiLed.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.card_elevated))
    }

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            MidiStreamService.getInstance()?.refreshNotification()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Edge-to-edge is enforced on targetSdk 35+, so keep content clear of the status/navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(findViewById<View>(R.id.rootScroll)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        midiLed = findViewById(R.id.midiLed)
        statusBadge = findViewById(R.id.statusBadge)
        ipInput = findViewById(R.id.ipInput)
        portInput = findViewById(R.id.portInput)
        discoverBtn = findViewById(R.id.discoverBtn)
        streamBtn = findViewById(R.id.streamBtn)
        backgroundStatusText = findViewById(R.id.backgroundStatusText)
        batteryOptBtn = findViewById(R.id.batteryOptBtn)
        usbStatusDot = findViewById(R.id.usbStatusDot)
        usbDeviceText = findViewById(R.id.usbDeviceText)
        refreshUsbBtn = findViewById(R.id.refreshUsbBtn)
        transposeDownBtn = findViewById(R.id.transposeDownBtn)
        transposeUpBtn = findViewById(R.id.transposeUpBtn)
        transposeText = findViewById(R.id.transposeText)
        sustainBtn = findViewById(R.id.sustainBtn)
        panicBtn = findViewById(R.id.panicBtn)
        guideBtn = findViewById(R.id.guideBtn)
        donateBtn = findViewById(R.id.donateBtn)
        pianoView = findViewById(R.id.pianoView)
        octDownBtn = findViewById(R.id.octDownBtn)
        octUpBtn = findViewById(R.id.octUpBtn)
        octText = findViewById(R.id.octText)
        velLabel = findViewById(R.id.velLabel)
        velSeek = findViewById(R.id.velSeek)
        packetCountText = findViewById(R.id.packetCountText)
        clearLogBtn = findViewById(R.id.clearLogBtn)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)

        val prefs = getSharedPreferences(MidiStreamService.PREFS_NAME, Context.MODE_PRIVATE)
        ipInput.setText(prefs.getString("pc_ip", ""))
        portInput.setText(prefs.getString("pc_port", "5050"))

        requestNotificationPermissionIfNeeded()
        MidiStreamService.startOrEnsure(this)

        discoverBtn.setOnClickListener { runDiscovery() }
        streamBtn.setOnClickListener { toggleStreaming() }
        batteryOptBtn.setOnClickListener { requestIgnoreBatteryOptimizations() }
        refreshUsbBtn.setOnClickListener {
            MidiStreamService.getInstance()?.scanAndOpenUsbMidi()
                ?: MidiStreamService.startOrEnsure(this)
        }
        guideBtn.setOnClickListener { showPcGuideDialog() }
        findViewById<TextView>(R.id.pcInstallHint).setOnClickListener { showPcGuideDialog() }
        donateBtn.setOnClickListener { showDonateDialog() }

        transposeDownBtn.setOnClickListener {
            MidiStreamService.getInstance()?.setTranspose(currentTranspose - 1)
        }
        transposeUpBtn.setOnClickListener {
            MidiStreamService.getInstance()?.setTranspose(currentTranspose + 1)
        }
        transposeText.setOnClickListener {
            if (currentTranspose != 0) {
                MidiStreamService.getInstance()?.setTranspose(0)
                Toast.makeText(this, "Transpose reset to 0", Toast.LENGTH_SHORT).show()
            }
        }
        sustainBtn.setOnClickListener {
            syncTargetToPrefsIfIdle()
            MidiStreamService.getInstance()?.toggleDigitalSustain()
        }
        panicBtn.setOnClickListener {
            pianoView.releaseAll()
            MidiStreamService.getInstance()?.sendPanic()
        }
        clearLogBtn.setOnClickListener {
            MidiStreamService.getInstance()?.clearLogs()
        }

        octDownBtn.setOnClickListener {
            pianoView.baseOctave -= 1
            octText.text = "C${pianoView.baseOctave}"
        }
        octUpBtn.setOnClickListener {
            pianoView.baseOctave += 1
            octText.text = "C${pianoView.baseOctave}"
        }

        velSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                keyVelocity = 20 + progress
                velLabel.text = "Vel: $keyVelocity"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        pianoView.onNoteOn = { note ->
            val svc = MidiStreamService.getInstance()
            if (svc != null) {
                if (!svc.currentState().isStreaming) {
                    val host = ipInput.text.toString().trim()
                    val port = portInput.text.toString().trim().toIntOrNull() ?: 5050
                    if (host.isNotEmpty() && port in 1..65535) {
                        svc.startStreaming(host, port)
                    }
                }
                svc.sendMidiMessage(byteArrayOf(0x90.toByte(), note.toByte(), keyVelocity.toByte()))
            }
        }
        pianoView.onNoteOff = { note ->
            MidiStreamService.getInstance()?.sendMidiMessage(
                byteArrayOf(0x80.toByte(), note.toByte(), 0)
            )
        }
    }

    override fun onStart() {
        super.onStart()
        MidiStreamService.addListener(this)
        updateBatteryBanner()
    }

    override fun onResume() {
        super.onResume()
        updateBatteryBanner()
    }

    override fun onStop() {
        super.onStop()
        MidiStreamService.removeListener(this)
        mainHandler.removeCallbacks(ledOffRunnable)
    }

    override fun onStateChanged(state: MidiStreamService.State) {
        isCurrentlyStreaming = state.isStreaming
        currentTranspose = state.transpose

        // Status badge
        if (state.isStreaming) {
            statusBadge.text = "● CONNECTED"
            statusBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
            statusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_green_dark))
            streamBtn.text = "Stop Streaming"
            streamBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_red))
            ipInput.isEnabled = false
            portInput.isEnabled = false
            backgroundStatusText.text = "Streaming active in background • Safe to turn screen off"
            backgroundStatusText.setTextColor(ContextCompat.getColor(this, R.color.accent_green))
        } else {
            statusBadge.text = "● IDLE"
            statusBadge.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            statusBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.card_elevated))
            streamBtn.text = "Start Streaming"
            streamBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_green))
            ipInput.isEnabled = true
            portInput.isEnabled = true
            backgroundStatusText.text = "Background streaming ready (works with screen off)"
            backgroundStatusText.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }

        // Sync IP/Port if empty or currently streaming
        if (state.isStreaming || ipInput.text.isNullOrBlank()) {
            if (state.targetHost.isNotEmpty() && ipInput.text.toString() != state.targetHost) {
                ipInput.setText(state.targetHost)
            }
            val portStr = state.targetPort.toString()
            if (portInput.text.toString() != portStr) {
                portInput.setText(portStr)
            }
        }

        // USB status
        val dotDrawable = usbStatusDot.background as? GradientDrawable
        if (state.usbDeviceName != null) {
            usbDeviceText.text = state.usbDeviceName
            usbDeviceText.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            dotDrawable?.setColor(ContextCompat.getColor(this, R.color.accent_green))
        } else {
            usbDeviceText.text = "No USB MIDI keyboard (plug via OTG)"
            usbDeviceText.setTextColor(ContextCompat.getColor(this, R.color.text_muted))
            dotDrawable?.setColor(ContextCompat.getColor(this, R.color.text_muted))
        }

        // Transpose & Sustain
        transposeText.text = "Tr: ${if (state.transpose > 0) "+${state.transpose}" else "${state.transpose}"}"
        updateSustainUi(state.sustainOn, state.sustainValue)

        // Packet stats
        packetCountText.text = "${state.packetCount} pkts • ${state.packetsPerSec}/s"

        // Update log view only when logs changed
        val tail = state.logs.lastOrNull()
        if (state.logs.size != lastRenderedLogCount || tail != lastRenderedLogTail) {
            lastRenderedLogCount = state.logs.size
            lastRenderedLogTail = tail
            logText.text = state.logs.joinToString("\n")
            logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onMidiActivity(message: ByteArray) {
        if (message.isEmpty()) return
        flashMidiLed()

        val status = message[0].toInt() and 0xFF
        val type = status and 0xF0
        if (message.size >= 3) {
            val d1 = message[1].toInt() and 0x7F
            val d2 = message[2].toInt() and 0x7F
            when (type) {
                0x90 -> pianoView.setExternalNote(d1, d2 > 0)
                0x80 -> pianoView.setExternalNote(d1, false)
                0xB0 -> if (d1 == 64) {
                    updateSustainUi(d2 >= 64, d2)
                }
            }
        }
    }

    private fun updateSustainUi(active: Boolean, value: Int) {
        pianoView.sustainActive = active
        if (active) {
            val pct = (value * 100) / 127
            sustainBtn.text = if (value >= 120) "Sustain: ON" else "Sustain: $pct%"
            sustainBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_indigo))
        } else {
            sustainBtn.text = if (value > 0) "Sustain: ${(value * 100) / 127}%" else "Sustain: OFF"
            sustainBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.btn_neutral))
        }
    }

    private fun flashMidiLed() {
        midiLed.setTextColor(ContextCompat.getColor(this, R.color.bg_dark))
        midiLed.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_green))
        mainHandler.removeCallbacks(ledOffRunnable)
        mainHandler.postDelayed(ledOffRunnable, 110L)
    }

    private fun toggleStreaming() {
        if (isCurrentlyStreaming) {
            MidiStreamService.requestStopStream(this)
        } else {
            val host = ipInput.text.toString().trim()
            val port = portInput.text.toString().trim().toIntOrNull()
            if (host.isEmpty() || port == null || port !in 1..65535) {
                Toast.makeText(this, "Enter a valid PC IP and Port, or tap Auto-Discover.", Toast.LENGTH_SHORT).show()
                MidiStreamService.getInstance()?.appendLog("Enter a valid PC IP and UDP port (or tap Auto-Discover).")
                return
            }
            MidiStreamService.requestStartStream(this, host, port)
        }
    }

    private fun syncTargetToPrefsIfIdle() {
        if (!isCurrentlyStreaming) {
            val host = ipInput.text.toString().trim()
            val port = portInput.text.toString().trim().toIntOrNull() ?: 5050
            if (host.isNotEmpty()) {
                getSharedPreferences(MidiStreamService.PREFS_NAME, Context.MODE_PRIVATE).edit()
                    .putString("pc_ip", host)
                    .putString("pc_port", port.toString())
                    .apply()
            }
        }
    }

    private fun runDiscovery() {
        val port = portInput.text.toString().trim().toIntOrNull() ?: 5050
        discoverBtn.isEnabled = false
        discoverBtn.text = "Searching..."
        MidiStreamService.getInstance()?.appendLog("Searching LAN for MidiLAN Receiver on UDP $port...")
        MidiUdpBridge.discoverServer(
            port = port,
            onFound = { ip, hostname, foundPort ->
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    discoverBtn.text = "Auto-Discover"
                    ipInput.setText(ip)
                    portInput.setText(foundPort.toString())
                    MidiStreamService.getInstance()?.appendLog("Found $hostname at $ip:$foundPort")
                    Toast.makeText(this, "Found $hostname ($ip)", Toast.LENGTH_SHORT).show()
                }
            },
            onTimeout = {
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    discoverBtn.text = "Auto-Discover"
                    MidiStreamService.getInstance()?.appendLog("No MidiLAN Receiver replied (check Wi-Fi / firewall).")
                }
            },
            onError = { err ->
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    discoverBtn.text = "Auto-Discover"
                    MidiStreamService.getInstance()?.appendLog("Discovery error: $err")
                }
            }
        )
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun updateBatteryBanner() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        batteryOptBtn.visibility = if (ignoring) View.GONE else View.VISIBLE
    }

    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            updateBatteryBanner()
            return
        }
        val directIntent = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        runCatching {
            startActivity(directIntent)
        }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun showPcGuideDialog() {
        val scroll = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 28, 48, 16)
        }
        scroll.addView(container)

        val steps = TextView(this).apply {
            text = """
                1. Download MidiLAN Receiver on your PC from the public GitHub Releases page:
                   • Ubuntu / Linux: MidiLAN-Linux-x64.tar.gz (or run python3 desktop/midilan_server.py)
                   • macOS (Intel): MidiLAN-macOS-Intel.zip
                   • macOS (Apple Silicon M1–M4): MidiLAN-macOS-AppleSilicon.zip
                   • Windows: MidiLAN-Windows.exe (+ install loopMIDI)

                2. Launch MidiLAN Receiver on your PC and make sure both your phone and PC are on the same Wi-Fi network.
                   • Linux firewall: sudo ufw allow 5050/udp
                   • macOS first launch: Right-click → Open (or run: xattr -cr MidiLAN.app)

                3. Plug your USB MIDI piano into your phone with a USB OTG cable (or use the built-in Digital Piano).

                4. Tap "Auto-Discover" → "Start Streaming" in this app. You can turn off your phone screen and control streaming from the notification bar.

                5. In your DAW (Ardour, Reaper, Logic, Ableton, FL Studio, Bitwig), select "MidiLAN Out" (or your loopMIDI port on Windows) as MIDI Input.
            """.trimIndent()
            setPadding(0, 0, 0, 20)
        }
        container.addView(steps)

        val dlBtn = Button(this).apply {
            text = "Download Latest Release (PC/Mac/Linux)"
            isAllCaps = false
            setOnClickListener { openUrl(DonationConfig.RELEASES_URL) }
        }
        container.addView(dlBtn)

        val repoBtn = Button(this).apply {
            text = "Open GitHub Repository"
            isAllCaps = false
            setOnClickListener { openUrl(DonationConfig.GITHUB_REPO_URL) }
        }
        container.addView(repoBtn)

        val copyBtn = Button(this).apply {
            text = "Copy Latest Download Link"
            isAllCaps = false
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("MidiLAN Releases", DonationConfig.RELEASES_URL))
                Toast.makeText(this@MainActivity, "Copied ${DonationConfig.RELEASES_URL}", Toast.LENGTH_SHORT).show()
            }
        }
        container.addView(copyBtn)

        val shareBtn = Button(this).apply {
            text = "Share Download Link to PC"
            isAllCaps = false
            setOnClickListener {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "MidiLAN Host PC Receiver Download")
                    putExtra(
                        Intent.EXTRA_TEXT,
                        "Download the latest MidiLAN Receiver for Linux, macOS, or Windows:\n${DonationConfig.RELEASES_URL}\n\nGitHub Repo:\n${DonationConfig.GITHUB_REPO_URL}"
                    )
                }
                startActivity(Intent.createChooser(shareIntent, "Send MidiLAN PC download link"))
            }
        }
        container.addView(shareBtn)

        AlertDialog.Builder(this)
            .setTitle("Host PC Install Guide")
            .setView(scroll)
            .setPositiveButton("Got It", null)
            .show()
    }

    private fun showDonateDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }

        val info = TextView(this).apply {
            text = "MidiLAN is 100% free and open-source — all features are unlocked for everyone.\n\nIf you enjoy the app and want to voluntarily tip the developer, you can buy me a coffee:"
            setPadding(0, 0, 0, 24)
        }
        container.addView(info)

        val bmcBtn = Button(this).apply {
            text = "☕ Buy Me a Coffee"
            isAllCaps = false
            setOnClickListener { openUrl(DonationConfig.BUY_ME_A_COFFEE_URL) }
        }
        container.addView(bmcBtn)

        val ghBtn = Button(this).apply {
            text = "View Open-Source Project on GitHub"
            isAllCaps = false
            setOnClickListener { openUrl(DonationConfig.GITHUB_REPO_URL) }
        }
        container.addView(ghBtn)

        AlertDialog.Builder(this)
            .setTitle("Support the Developer")
            .setView(container)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }
}
