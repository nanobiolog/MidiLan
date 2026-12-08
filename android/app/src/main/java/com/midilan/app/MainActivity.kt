package com.midilan.app

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var midiManager: MidiManager
    private lateinit var bridge: MidiUdpBridge
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var statusBadge: TextView
    private lateinit var ipInput: EditText
    private lateinit var portInput: EditText
    private lateinit var discoverBtn: Button
    private lateinit var streamBtn: Button
    private lateinit var usbDeviceText: TextView
    private lateinit var refreshUsbBtn: Button
    private lateinit var testNoteBtn: Button
    private lateinit var packetCountText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    private var openDevice: MidiDevice? = null
    private val openPorts = mutableListOf<MidiOutputPort>()
    private var packetCount = 0L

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

        statusBadge = findViewById(R.id.statusBadge)
        ipInput = findViewById(R.id.ipInput)
        portInput = findViewById(R.id.portInput)
        discoverBtn = findViewById(R.id.discoverBtn)
        streamBtn = findViewById(R.id.streamBtn)
        usbDeviceText = findViewById(R.id.usbDeviceText)
        refreshUsbBtn = findViewById(R.id.refreshUsbBtn)
        testNoteBtn = findViewById(R.id.testNoteBtn)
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

        midiManager = getSystemService(Context.MIDI_SERVICE) as MidiManager
        midiManager.registerDeviceCallback(deviceCallback, mainHandler)

        discoverBtn.setOnClickListener { runDiscovery() }
        streamBtn.setOnClickListener { toggleStreaming() }
        refreshUsbBtn.setOnClickListener { scanAndOpenUsbMidi() }
        testNoteBtn.setOnClickListener { sendTestNote() }

        scanAndOpenUsbMidi()
    }

    override fun onDestroy() {
        super.onDestroy()
        midiManager.unregisterDeviceCallback(deviceCallback)
        closeCurrentMidiDevice()
        stopStreaming()
    }

    private fun toggleStreaming() {
        if (bridge.isRunning()) {
            stopStreaming()
        } else {
            startStreaming()
        }
    }

    private fun startStreaming() {
        val host = ipInput.text.toString().trim()
        val port = portInput.text.toString().trim().toIntOrNull()
        if (host.isEmpty() || port == null || port !in 1..65535) {
            appendLog("Enter a valid PC IP and UDP port.")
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
        streamBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFDC2626.toInt())
        ipInput.isEnabled = false
        portInput.isEnabled = false
        appendLog("Streaming UDP -> $host:$port")
    }

    private fun stopStreaming() {
        bridge.stop()
        releaseLocks()
        statusBadge.text = "● IDLE"
        statusBadge.setTextColor(0xFFA1A1AA.toInt())
        streamBtn.text = "Start Streaming"
        streamBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF16A34A.toInt())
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

    private fun sendTestNote() {
        if (!bridge.isRunning()) {
            startStreaming()
            if (!bridge.isRunning()) return
        }
        bridge.sendMidi(byteArrayOf(0x90.toByte(), 60, 100))
        mainHandler.postDelayed({
            bridge.sendMidi(byteArrayOf(0x80.toByte(), 60, 0))
        }, 250)
    }

    @Suppress("DEPRECATION")
    private fun scanAndOpenUsbMidi() {
        val devices = midiManager.devices
        val target = devices.firstOrNull { it.outputPortCount > 0 }
        if (target == null) {
            usbDeviceText.text = "No USB MIDI device connected (plug piano via OTG)"
            return
        }

        val label = deviceLabel(target)
        usbDeviceText.text = "Connected: $label"
        closeCurrentMidiDevice()

        midiManager.openDevice(target, { device ->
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
                            bridge.sendMidi(msg.copyOfRange(offset, offset + count))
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
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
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
