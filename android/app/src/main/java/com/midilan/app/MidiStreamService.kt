package com.midilan.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent Foreground Service that keeps USB MIDI and UDP LAN streaming alive
 * even when the phone screen is turned off or the app is in the background.
 *
 * Displays a constant status notification (Connected / Idle) with Stop, Start,
 * Open App, and Exit controls.
 */
class MidiStreamService : Service() {

    data class State(
        val isStreaming: Boolean = false,
        val targetHost: String = "",
        val targetPort: Int = 5050,
        val usbDeviceName: String? = null,
        val transpose: Int = 0,
        val sustainOn: Boolean = false,
        val sustainValue: Int = 0,
        val packetCount: Long = 0L,
        val packetsPerSec: Int = 0,
        val logs: List<String> = emptyList()
    )

    interface Listener {
        fun onStateChanged(state: State)
        fun onMidiActivity(message: ByteArray)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var bridge: MidiUdpBridge
    private var midiManager: MidiManager? = null
    private var openDevice: MidiDevice? = null
    private val openPorts = mutableListOf<MidiOutputPort>()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile private var isStreaming: Boolean = false
    @Volatile private var targetHost: String = ""
    @Volatile private var targetPort: Int = 5050
    @Volatile private var usbDeviceName: String? = null
    @Volatile private var transpose: Int = 0
    @Volatile private var sustainOn: Boolean = false
    @Volatile private var sustainValue: Int = 0

    private val packetCount = AtomicLong(0L)
    private val ppsCounter = AtomicInteger(0)
    @Volatile private var lastPps: Int = 0
    private var notifTickCounter = 0

    private val logLock = Any()
    private val logLines = ArrayDeque<String>(MAX_LOG_LINES + 10)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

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

    private val uiTicker = object : Runnable {
        override fun run() {
            lastPps = ppsCounter.getAndSet(0)
            dispatchState()
            notifTickCounter++
            if (isStreaming && notifTickCounter >= 4) {
                notifTickCounter = 0
                updateNotification()
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        targetHost = prefs.getString("pc_ip", "") ?: ""
        targetPort = prefs.getString("pc_port", "5050")?.toIntOrNull() ?: 5050

        bridge = MidiUdpBridge(
            onPacketSent = { data ->
                packetCount.incrementAndGet()
                ppsCounter.incrementAndGet()
                appendLog("TX ${formatMidi(data)}", notifyImmediately = false)
                notifyMidiActivity(data)
            },
            onError = { err ->
                mainHandler.post {
                    appendLog("UDP Error: $err")
                    stopStreaming(keepForegroundIdle = true)
                }
            },
            onTransientError = { err ->
                appendLog(err)
            }
        )

        midiManager = getSystemService(Context.MIDI_SERVICE) as? MidiManager
        midiManager?.registerDeviceCallback(deviceCallback, mainHandler)
        scanAndOpenUsbMidi()

        promoteToForeground()
        mainHandler.postDelayed(uiTicker, 1000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Ensure foreground promotion on every startForegroundService call
        promoteToForeground()

        when (intent?.action) {
            ACTION_START_STREAM -> {
                val host = intent.getStringExtra(EXTRA_HOST)?.trim().orEmpty().ifEmpty { targetHost }
                val port = intent.getIntExtra(EXTRA_PORT, targetPort)
                startStreaming(host, port)
            }
            ACTION_STOP_STREAM -> {
                stopStreaming(keepForegroundIdle = true)
            }
            ACTION_EXIT_SERVICE -> {
                stopStreaming(keepForegroundIdle = false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_USB -> {
                scanAndOpenUsbMidi()
            }
            ACTION_PANIC -> {
                sendPanic()
            }
            ACTION_SET_TRANSPOSE -> {
                val value = intent.getIntExtra(EXTRA_TRANSPOSE, 0)
                setTranspose(value)
            }
            ACTION_TOGGLE_SUSTAIN -> {
                toggleDigitalSustain()
            }
            ACTION_CLEAR_LOG -> {
                clearLogs()
            }
            ACTION_ENSURE_IDLE, null -> {
                updateNotification()
                dispatchState()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // Keep running in background if actively streaming; clean up if idle.
        if (!isStreaming) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(uiTicker)
        midiManager?.unregisterDeviceCallback(deviceCallback)
        closeCurrentMidiDevice()
        stopStreaming(keepForegroundIdle = false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun startStreaming(host: String, port: Int) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty() || port !in 1..65535) {
            appendLog("Enter a valid PC IP and UDP port (or tap Auto-Discover).")
            dispatchState()
            return
        }

        targetHost = cleanHost
        targetPort = port

        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("pc_ip", cleanHost)
            .putString("pc_port", port.toString())
            .apply()

        acquireLocks()
        bridge.start(cleanHost, port)
        isStreaming = true
        appendLog("Streaming UDP -> $cleanHost:$port (Background active)")
        updateNotification()
        dispatchState()
    }

    fun stopStreaming(keepForegroundIdle: Boolean) {
        val wasStreaming = isStreaming
        bridge.stop()
        releaseLocks()
        isStreaming = false
        lastPps = 0
        ppsCounter.set(0)
        if (wasStreaming) {
            appendLog("Streaming stopped (Idle).")
        }
        if (keepForegroundIdle) {
            updateNotification()
        }
        dispatchState()
    }

    fun setTranspose(value: Int) {
        transpose = value.coerceIn(-12, 12)
        dispatchState()
    }

    fun toggleDigitalSustain() {
        val next = !sustainOn
        sustainOn = next
        sustainValue = if (next) 127 else 0
        if (!isStreaming && targetHost.isNotEmpty()) {
            startStreaming(targetHost, targetPort)
        }
        bridge.sendMidi(byteArrayOf(0xB0.toByte(), 64, sustainValue.toByte()))
        dispatchState()
    }

    fun sendPanic() {
        sustainOn = false
        sustainValue = 0
        for (ch in 0..15) {
            // Sustain Off (CC 64), All Sound Off (CC 120), All Notes Off (CC 123)
            bridge.sendMidi(byteArrayOf((0xB0 or ch).toByte(), 64, 0))
            bridge.sendMidi(byteArrayOf((0xB0 or ch).toByte(), 120, 0))
            bridge.sendMidi(byteArrayOf((0xB0 or ch).toByte(), 123, 0))
        }
        appendLog("PANIC: Sustain Off + All Notes Off sent on Ch 1–16.")
        dispatchState()
    }

    fun sendMidiMessage(raw: ByteArray, autoStartIfConfigured: Boolean = false) {
        if (raw.isEmpty()) return
        if (autoStartIfConfigured && !isStreaming && targetHost.isNotEmpty()) {
            startStreaming(targetHost, targetPort)
        }
        val out = applyTranspose(raw)
        trackSustainState(out)
        if (isStreaming) {
            bridge.sendMidi(out)
        } else {
            // Still notify UI for local piano/USB preview even while idle
            notifyMidiActivity(out)
        }
    }

    fun clearLogs() {
        synchronized(logLock) {
            logLines.clear()
        }
        dispatchState()
    }

    fun refreshNotification() {
        updateNotification()
    }

    fun currentState(): State {
        val snapshot = synchronized(logLock) { logLines.toList() }
        return State(
            isStreaming = isStreaming,
            targetHost = targetHost,
            targetPort = targetPort,
            usbDeviceName = usbDeviceName,
            transpose = transpose,
            sustainOn = sustainOn,
            sustainValue = sustainValue,
            packetCount = packetCount.get(),
            packetsPerSec = lastPps,
            logs = snapshot
        )
    }

    private fun applyTranspose(raw: ByteArray): ByteArray {
        val out = raw.copyOf()
        val type = out[0].toInt() and 0xF0
        val tr = transpose
        if (tr != 0 && (type == 0x80 || type == 0x90 || type == 0xA0) && out.size >= 3) {
            val n = ((out[1].toInt() and 0x7F) + tr).coerceIn(0, 127)
            out[1] = n.toByte()
        }
        return out
    }

    private fun trackSustainState(msg: ByteArray) {
        if (msg.size >= 3 && (msg[0].toInt() and 0xF0) == 0xB0) {
            val cc = msg[1].toInt() and 0x7F
            if (cc == 64) {
                val value = msg[2].toInt() and 0x7F
                val pressed = value >= 64
                if (sustainValue != value || sustainOn != pressed) {
                    sustainValue = value
                    sustainOn = pressed
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun scanAndOpenUsbMidi() {
        val mgr = midiManager
        if (mgr == null) {
            usbDeviceName = null
            dispatchState()
            return
        }
        val devices = mgr.devices
        val target = devices.firstOrNull { it.outputPortCount > 0 }
        if (target == null) {
            closeCurrentMidiDevice()
            usbDeviceName = null
            updateNotification()
            dispatchState()
            return
        }

        val label = deviceLabel(target)
        usbDeviceName = label
        closeCurrentMidiDevice()
        updateNotification()
        dispatchState()

        mgr.openDevice(target, { device ->
            if (device == null) {
                appendLog("Failed to open MIDI device: $label")
                usbDeviceName = null
                updateNotification()
                dispatchState()
                return@openDevice
            }
            openDevice = device
            for (i in 0 until target.outputPortCount) {
                val port = device.openOutputPort(i) ?: continue
                // Dedicated MidiFramer per output port cleanly handles Running Status,
                // concatenated USB-MIDI packets, continuous Sustain Pedal (CC 64) bursts,
                // and filters Active Sensing (0xFE).
                val framer = MidiFramer(filterActiveSensing = true) { framedMsg ->
                    sendMidiMessage(framedMsg, autoStartIfConfigured = false)
                }
                port.connect(object : MidiReceiver() {
                    override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                        if (count > 0) {
                            framer.parse(msg, offset, count)
                        }
                    }
                })
                openPorts.add(port)
            }
            appendLog("USB MIDI ready: $label (${openPorts.size} port(s))")
            updateNotification()
            dispatchState()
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
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MidiLAN::StreamWakeLock").apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire()
        }

        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (wifiLock == null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "MidiLAN::WifiLock").apply {
                setReferenceCounted(false)
            }
        }
        if (wifiLock?.isHeld == false) {
            wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MidiLAN Background Streaming",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps MIDI streaming active when the screen is off and shows connection status."
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 100, openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val usbSummary = usbDeviceName ?: "Digital Piano"

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_midi)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (isStreaming) {
            val stopIntent = Intent(this, MidiStreamService::class.java).apply {
                action = ACTION_STOP_STREAM
            }
            val stopPending = PendingIntent.getService(
                this, 101, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            builder
                .setContentTitle("MidiLAN • Connected")
                .setContentText("Streaming to $targetHost:$targetPort • $usbSummary")
                .setSubText("${packetCount.get()} pkts")
                .setColor(0xFF16A34A.toInt())
                .addAction(0, "Stop", stopPending)
                .addAction(0, "Open App", openPending)
        } else {
            val exitIntent = Intent(this, MidiStreamService::class.java).apply {
                action = ACTION_EXIT_SERVICE
            }
            val exitPending = PendingIntent.getService(
                this, 102, exitIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val idleText = if (usbDeviceName != null) {
                "USB: $usbDeviceName • Open app to stream"
            } else {
                "Idle • Open app to connect & stream"
            }

            builder
                .setContentTitle("MidiLAN • Idle")
                .setContentText(idleText)
                .setColor(0xFF64748B.toInt())

            if (targetHost.isNotEmpty()) {
                val startIntent = Intent(this, MidiStreamService::class.java).apply {
                    action = ACTION_START_STREAM
                    putExtra(EXTRA_HOST, targetHost)
                    putExtra(EXTRA_PORT, targetPort)
                }
                val startPending = PendingIntent.getService(
                    this, 103, startIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(0, "Start", startPending)
            }
            builder.addAction(0, "Open App", openPending)
            builder.addAction(0, "Exit", exitPending)
        }

        return builder.build()
    }

    fun appendLog(line: String, notifyImmediately: Boolean = true) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val entry = "[$ts] $line"
        synchronized(logLock) {
            logLines.addLast(entry)
            while (logLines.size > MAX_LOG_LINES) {
                logLines.removeFirst()
            }
        }
        if (notifyImmediately) {
            dispatchState()
        }
    }

    private fun dispatchState() {
        val snapshot = currentState()
        mainHandler.post {
            listeners.forEach { it.onStateChanged(snapshot) }
        }
    }

    private fun notifyMidiActivity(msg: ByteArray) {
        if (listeners.isEmpty()) return
        mainHandler.post {
            listeners.forEach { it.onMidiActivity(msg) }
        }
    }

    companion object {
        const val CHANNEL_ID = "midilan_stream_channel"
        const val NOTIFICATION_ID = 5050
        const val PREFS_NAME = "midilan"
        private const val MAX_LOG_LINES = 120

        const val ACTION_ENSURE_IDLE = "com.midilan.app.action.ENSURE_IDLE"
        const val ACTION_START_STREAM = "com.midilan.app.action.START_STREAM"
        const val ACTION_STOP_STREAM = "com.midilan.app.action.STOP_STREAM"
        const val ACTION_EXIT_SERVICE = "com.midilan.app.action.EXIT_SERVICE"
        const val ACTION_REFRESH_USB = "com.midilan.app.action.REFRESH_USB"
        const val ACTION_PANIC = "com.midilan.app.action.PANIC"
        const val ACTION_SET_TRANSPOSE = "com.midilan.app.action.SET_TRANSPOSE"
        const val ACTION_TOGGLE_SUSTAIN = "com.midilan.app.action.TOGGLE_SUSTAIN"
        const val ACTION_CLEAR_LOG = "com.midilan.app.action.CLEAR_LOG"

        const val EXTRA_HOST = "extra_host"
        const val EXTRA_PORT = "extra_port"
        const val EXTRA_TRANSPOSE = "extra_transpose"

        @Volatile
        private var instance: MidiStreamService? = null
        private val listeners = CopyOnWriteArraySet<Listener>()

        fun addListener(listener: Listener) {
            listeners.add(listener)
            instance?.let { listener.onStateChanged(it.currentState()) }
        }

        fun removeListener(listener: Listener) {
            listeners.remove(listener)
        }

        fun getInstance(): MidiStreamService? = instance

        fun startOrEnsure(context: Context) {
            val intent = Intent(context, MidiStreamService::class.java).apply {
                action = ACTION_ENSURE_IDLE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun requestStartStream(context: Context, host: String, port: Int) {
            val intent = Intent(context, MidiStreamService::class.java).apply {
                action = ACTION_START_STREAM
                putExtra(EXTRA_HOST, host)
                putExtra(EXTRA_PORT, port)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun requestStopStream(context: Context) {
            val svc = instance
            if (svc != null) {
                svc.stopStreaming(keepForegroundIdle = true)
            } else {
                val intent = Intent(context, MidiStreamService::class.java).apply {
                    action = ACTION_STOP_STREAM
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun formatMidi(data: ByteArray): String {
            if (data.isEmpty()) return ""
            val status = data[0].toInt() and 0xFF
            val type = status and 0xF0
            val ch = (status and 0x0F) + 1
            return when {
                type == 0x90 && data.size >= 3 -> {
                    val n = data[1].toInt() and 0x7F
                    val v = data[2].toInt() and 0x7F
                    if (v == 0) "CH$ch NoteOff ${noteName(n)}" else "CH$ch NoteOn ${noteName(n)} v=$v"
                }
                type == 0x80 && data.size >= 3 -> "CH$ch NoteOff ${noteName(data[1].toInt() and 0x7F)}"
                type == 0xB0 && data.size >= 3 -> {
                    val cc = data[1].toInt() and 0x7F
                    val v = data[2].toInt() and 0x7F
                    if (cc == 64) {
                        val label = when {
                            v >= 64 -> "ON"
                            v == 0 -> "OFF"
                            else -> "HALF"
                        }
                        "CH$ch Sustain $label ($v)"
                    } else {
                        "CH$ch CC#$cc=$v"
                    }
                }
                type == 0xE0 && data.size >= 3 -> {
                    val v = ((data[2].toInt() and 0x7F) shl 7) or (data[1].toInt() and 0x7F)
                    "CH$ch PitchBend ${v - 8192}"
                }
                else -> data.joinToString(" ") { "%02X".format(it) }
            }
        }

        private val NOTE_NAMES = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

        private fun noteName(note: Int): String {
            val oct = (note / 12) - 1
            return "${NOTE_NAMES[note % 12]}$oct"
        }
    }
}
