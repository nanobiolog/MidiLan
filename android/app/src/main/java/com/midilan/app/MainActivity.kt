package com.midilan.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : AppCompatActivity() {

    private var midiManager: MidiManager? = null
    private lateinit var bridge: MidiUdpBridge
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var statusBadge: TextView
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var discoverBtn: Button
    private lateinit var streamBtn: Button
    private lateinit var usbDeviceText: TextView
    private lateinit var refreshUsbBtn: Button
    private lateinit var transposeDownBtn: Button
    private lateinit var transposeUpBtn: Button
    private lateinit var transposeText: TextView
    private lateinit var panicBtn: Button
    private lateinit var guideBtn: Button
    private lateinit var donateBtn: Button
    private lateinit var pianoView: PianoKeyboardView
    private lateinit var octDownBtn: Button
    private lateinit var octUpBtn: Button
    private lateinit var octText: TextView
    private lateinit var sustainBtn: Button
    private lateinit var velLabel: TextView
    private lateinit var velSeek: SeekBar
    private lateinit var packetCountText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    private var openDevice: MidiDevice? = null
    private val openPorts = mutableListOf<MidiOutputPort>()
    private var packetCount = 0L
    private var transpose = 0
    private var sustainOn = false
    private var keyVelocity = 100

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private val deviceCallback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            appendLog("USB MIDI added: ${deviceLabel(device)}")
            scanAndOpenUsbMidi()
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            appendLog("USB MIDI removed: ${deviceLabel(device)}")
            closeCurrentMidiDevice()
            scanAndOpenUsbMidi()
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

        statusBadge = findViewById(R.id.statusBadge)
        ipInput = findViewById(R.id.ipInput)
        portInput = findViewById(R.id.portInput)
        discoverBtn = findViewById(R.id.discoverBtn)
        streamBtn = findViewById(R.id.streamBtn)
        usbDeviceText = findViewById(R.id.usbDeviceText)
        refreshUsbBtn = findViewById(R.id.refreshUsbBtn)
        transposeDownBtn = findViewById(R.id.transposeDownBtn)
        transposeUpBtn = findViewById(R.id.transposeUpBtn)
        transposeText = findViewById(R.id.transposeText)
        panicBtn = findViewById(R.id.panicBtn)
        guideBtn = findViewById(R.id.guideBtn)
        donateBtn = findViewById(R.id.donateBtn)
        pianoView = findViewById(R.id.pianoView)
        octDownBtn = findViewById(R.id.octDownBtn)
        octUpBtn = findViewById(R.id.octUpBtn)
        octText = findViewById(R.id.octText)
        sustainBtn = findViewById(R.id.sustainBtn)
        velLabel = findViewById(R.id.velLabel)
        velSeek = findViewById(R.id.velSeek)
        packetCountText = findViewById(R.id.packetCountText)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)

        val prefs = getSharedPreferences("midilan", Context.MODE_PRIVATE)
        ipInput.setText(prefs.getString("pc_ip", ""))
        portInput.setText(prefs.getString("pc_port", "5050"))

        bridge = MidiUdpBridge(
            onPacketSent = { data ->
                mainHandler.post {
                    packetCount++
                    packetCountText.text = "Packets: $packetCount"
                    appendLog("TX ${formatMidi(data)}")
                }
            },
            onError = { err ->
                mainHandler.post {
                    appendLog("UDP Error: $err")
                    stopStreaming()
                }
            }
        )

        midiManager = getSystemService(Context.MIDI_SERVICE) as? MidiManager
        midiManager?.registerDeviceCallback(deviceCallback, mainHandler)

        discoverBtn.setOnClickListener { runDiscovery() }
        streamBtn.setOnClickListener { toggleStreaming() }
        refreshUsbBtn.setOnClickListener { scanAndOpenUsbMidi() }
        guideBtn.setOnClickListener { showPcGuideDialog() }
        findViewById<TextView>(R.id.pcInstallHint).setOnClickListener { showPcGuideDialog() }
        donateBtn.setOnClickListener { showDonateDialog() }

        transposeDownBtn.setOnClickListener { setTranspose(transpose - 1) }
        transposeUpBtn.setOnClickListener { setTranspose(transpose + 1) }
        panicBtn.setOnClickListener { sendPanic() }

        octDownBtn.setOnClickListener {
            pianoView.baseOctave -= 1
            octText.text = "C${pianoView.baseOctave}"
        }
        octUpBtn.setOnClickListener {
            pianoView.baseOctave += 1
            octText.text = "C${pianoView.baseOctave}"
        }
        sustainBtn.setOnClickListener { toggleSustain() }

        velSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                keyVelocity = 20 + progress
                velLabel.text = "Velocity: $keyVelocity"
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        pianoView.onNoteOn = { note ->
            ensureStreamingIfConfigured()
            sendWithTranspose(byteArrayOf(0x90.toByte(), note.toByte(), keyVelocity.toByte()))
        }
        pianoView.onNoteOff = { note ->
            sendWithTranspose(byteArrayOf(0x80.toByte(), note.toByte(), 0))
        }

        scanAndOpenUsbMidi()
    }

    override fun onDestroy() {
        super.onDestroy()
        midiManager?.unregisterDeviceCallback(deviceCallback)
        closeCurrentMidiDevice()
        stopStreaming()
    }

    private fun setTranspose(value: Int) {
        transpose = value.coerceIn(-12, 12)
        transposeText.text = "Tr: ${if (transpose > 0) "+$transpose" else "$transpose"}"
    }

    private fun toggleSustain() {
        sustainOn = !sustainOn
        ensureStreamingIfConfigured()
        val v = if (sustainOn) 127 else 0
        bridge.sendMidi(byteArrayOf(0xB0.toByte(), 64, v.toByte()))
        sustainBtn.backgroundTintList = ColorStateList.valueOf(
            if (sustainOn) 0xFF2563EB.toInt() else 0xFF334155.toInt()
        )
    }

    private fun sendPanic() {
        pianoView.releaseAll()
        if (sustainOn) toggleSustain()
        for (ch in 0..15) {
            bridge.sendMidi(byteArrayOf((0xB0 or ch).toByte(), 120, 0))
            bridge.sendMidi(byteArrayOf((0xB0 or ch).toByte(), 123, 0))
        }
        appendLog("PANIC: All Notes Off sent.")
    }

    private fun ensureStreamingIfConfigured() {
        if (!bridge.isRunning() && ipInput.text.toString().trim().isNotEmpty()) {
            startStreaming()
        }
    }

    private fun sendWithTranspose(raw: ByteArray) {
        if (raw.isEmpty()) return
        val out = raw.copyOf()
        val type = out[0].toInt() and 0xF0
        if (transpose != 0 && (type == 0x80 || type == 0x90 || type == 0xA0) && out.size >= 3) {
            val n = ((out[1].toInt() and 0x7F) + transpose).coerceIn(0, 127)
            out[1] = n.toByte()
        }
        bridge.sendMidi(out)
    }

    private fun toggleStreaming() {
        if (bridge.isRunning()) stopStreaming() else startStreaming()
    }

    private fun startStreaming() {
        val host = ipInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            appendLog("Enter a valid PC IP and UDP port (or tap Auto-Discover).")
            return
        }

        getSharedPreferences("midilan", Context.MODE_PRIVATE).edit()
            .putString("pc_ip", host)
            .putString("pc_port", port.toString())
            .apply()

        acquireLocks()
        bridge.start(host, port)
        statusBadge.text = "● STREAMING"
        statusBadge.setTextColor(0xFF4ADE80.toInt())
        streamBtn.text = "Stop Streaming"
        streamBtn.backgroundTintList = ColorStateList.valueOf(0xFFDC2626.toInt())
        ipInput.isEnabled = false
        portInput.isEnabled = false
        appendLog("Streaming UDP -> $host:$port")
    }

    private fun stopStreaming() {
        bridge.stop()
        releaseLocks()
        statusBadge.text = "● IDLE"
        statusBadge.setTextColor(0xFF94A3B8.toInt())
        streamBtn.text = "Start Streaming"
        streamBtn.backgroundTintList = ColorStateList.valueOf(0xFF16A34A.toInt())
        ipInput.isEnabled = true
        portInput.isEnabled = true
    }

    private fun runDiscovery() {
        val port = portInput.text.toString().trim().toIntOrNull() ?: 5050
        discoverBtn.isEnabled = false
        appendLog("Searching LAN for MidiLAN Receiver on UDP $port...")
        MidiUdpBridge.discoverServer(
            port = port,
            onFound = { ip, hostname, foundPort ->
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    ipInput.setText(ip)
                    portInput.setText(foundPort.toString())
                    appendLog("Found $hostname at $ip:$foundPort")
                }
            },
            onTimeout = {
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    appendLog("No MidiLAN Receiver replied (check Wi-Fi / firewall).")
                }
            },
            onError = { err ->
                mainHandler.post {
                    discoverBtn.isEnabled = true
                    appendLog("Discovery error: $err")
                }
            }
        )
    }

    @Suppress("DEPRECATION")
    private fun scanAndOpenUsbMidi() {
        val mgr = midiManager
        if (mgr == null) {
            usbDeviceText.text = "USB MIDI unavailable (use Digital Piano below)"
            return
        }
        val devices = mgr.devices
        val target = devices.firstOrNull { it.outputPortCount > 0 }
        if (target == null) {
            usbDeviceText.text = "No USB MIDI keyboard detected (plug via OTG)"
            return
        }

        val label = deviceLabel(target)
        usbDeviceText.text = "Connected: $label"
        closeCurrentMidiDevice()

        mgr.openDevice(target, { device ->
            if (device == null) {
                appendLog("Failed to open MIDI device: $label")
                return@openDevice
            }
            openDevice = device
            for (i in 0 until target.outputPortCount) {
                val port = device.openOutputPort(i) ?: continue
                port.connect(object : MidiReceiver() {
                    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                        if (count > 0) {
                            sendWithTranspose(msg.copyOfRange(offset, offset + count))
                        }
                    }
                })
                openPorts.add(port)
            }
            appendLog("Listening to $label (${openPorts.size} output port(s))")
        }, mainHandler)
    }

    private fun closeCurrentMidiDevice() {
        openPorts.forEach { runCatching { it.close() } }
        openPorts.clear()
        runCatching { openDevice?.close() }
        openDevice = null
    }

    private fun deviceLabel(info: MidiDeviceInfo): String {
        val props: Bundle = info.properties
        val product = props.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
        val name = props.getString(MidiDeviceInfo.PROPERTY_NAME)
        val mfg = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER)
        return listOfNotNull(mfg, product ?: name).joinToString(" ").ifBlank { "MIDI Device #${info.id}" }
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

                4. Tap "Auto-Discover" → "Start Streaming" in this app.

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

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (wakeLock == null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MidiLAN::StreamWakeLock")
        }
        if (wakeLock?.isHeld == false) wakeLock?.acquire(4 * 60 * 60 * 1000L)

        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (wifiLock == null) {
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MidiLAN::WifiLock")
        }
        if (wifiLock?.isHeld == false) wifiLock?.acquire()
    }

    private fun releaseLocks() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
        if (wifiLock?.isHeld == true) wifiLock?.release()
    }

    private fun appendLog(line: String) {
        val current = logText.text.toString()
        val lines = (current.lines() + line).takeLast(120)
        logText.text = lines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun formatMidi(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val status = data[0].toInt() and 0xFF
        val type = status and 0xF0
        val ch = (status and 0x0F) + 1
        return when {
            type == 0x90 && data.size >= 3 -> {
                val n = data[1].toInt() and 0x7F
                val v = data[2].toInt() and 0x7F
                if (v == 0) "CH$ch NoteOff($n)" else "CH$ch NoteOn($n) vel=$v"
            }
            type == 0x80 && data.size >= 3 -> "CH$ch NoteOff(${data[1].toInt() and 0x7F})"
            type == 0xB0 && data.size >= 3 -> "CH$ch CC#${data[1].toInt() and 0x7F}=${data[2].toInt() and 0x7F}"
            else -> data.joinToString(" ") { "%02X".format(it) }
        }
    }
}
