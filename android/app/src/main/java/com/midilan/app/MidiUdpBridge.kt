package com.midilan.app

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency, resilient background UDP sender for raw MIDI packets and LAN discovery.
 *
 * Automatically recovers from transient socket/Wi-Fi errors (such as ENOBUFS during
 * rapid half-damper sustain pedal CC bursts) instead of aborting the stream.
 */
class MidiUdpBridge(
    private val onPacketSent: (ByteArray) -> Unit,
    private val onError: (String) -> Unit,
    private val onTransientError: ((String) -> Unit)? = null
) {
    private val running = AtomicBoolean(false)
    private val queue = LinkedBlockingQueue<ByteArray>(2048)
    private var worker: Thread? = null
    private var socket: DatagramSocket? = null

    @Volatile
    private var targetAddress: InetAddress? = null

    @Volatile
    private var targetPort: Int = 5050

    fun isRunning(): Boolean = running.get()

    fun start(host: String, port: Int) {
        stop()
        targetPort = port
        running.set(true)
        queue.clear()

        worker = Thread({
            try {
                targetAddress = InetAddress.getByName(host)
            } catch (e: Exception) {
                if (running.get()) {
                    running.set(false)
                    onError("Cannot resolve host '$host': ${e.message ?: "unknown error"}")
                }
                return@Thread
            }

            var sock: DatagramSocket? = null
            var consecutiveErrors = 0
            var lastErrorLogMs = 0L

            try {
                sock = openSocket()
                socket = sock

                while (running.get()) {
                    val data = try {
                        queue.poll(200, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        if (!running.get()) break
                        continue
                    } ?: continue

                    val addr = targetAddress ?: continue

                    try {
                        if (sock == null || sock.isClosed) {
                            sock = openSocket()
                            socket = sock
                        }
                        val pkt = DatagramPacket(data, data.size, addr, targetPort)
                        sock.send(pkt)
                        consecutiveErrors = 0
                        onPacketSent(data)
                    } catch (e: IOException) {
                        if (!running.get()) break
                        consecutiveErrors++
                        val now = System.currentTimeMillis()
                        if (now - lastErrorLogMs > 2000L) {
                            lastErrorLogMs = now
                            onTransientError?.invoke("UDP hiccup (recovering): ${e.message ?: "I/O error"}")
                        }
                        // Recreate socket after repeated failures (e.g., Wi-Fi roam or sleep wake)
                        if (consecutiveErrors >= 3) {
                            runCatching { sock?.close() }
                            sock = null
                            socket = null
                        }
                        try {
                            Thread.sleep(if (consecutiveErrors < 3) 10L else 100L)
                        } catch (_: InterruptedException) {
                            if (!running.get()) break
                        }
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    running.set(false)
                    onError(e.message ?: "UDP send error")
                }
            } finally {
                runCatching { sock?.close() }
                runCatching { socket?.close() }
                socket = null
            }
        }, "MidiLanUdpSender").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun openSocket(): DatagramSocket {
        return DatagramSocket().apply {
            try {
                trafficClass = 0x10 // IPTOS_LOWDELAY
                sendBufferSize = 65536
            } catch (_: Exception) {
                // Non-fatal on restricted devices
            }
        }
    }

    fun sendMidi(bytes: ByteArray) {
        if (!running.get() || bytes.isEmpty()) return
        if (!queue.offer(bytes)) {
            // Queue is full (extreme burst): drop oldest non-critical packet if possible
            // so Note Off and Sustain Pedal release (CC 64 = 0) are never lost.
            val dropped = queue.poll()
            if (dropped != null && isCriticalRelease(dropped)) {
                // Re-insert critical release and drop another
                queue.poll()
                queue.offer(dropped)
            }
            queue.offer(bytes)
        }
    }

    private fun isCriticalRelease(msg: ByteArray): Boolean {
        if (msg.size < 3) return false
        val type = msg[0].toInt() and 0xF0
        val d1 = msg[1].toInt() and 0x7F
        val d2 = msg[2].toInt() and 0x7F
        return type == 0x80 ||
            (type == 0x90 && d2 == 0) ||
            (type == 0xB0 && (d1 == 64 || d1 == 120 || d1 == 123) && d2 == 0)
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker?.join(500)
        worker = null
        runCatching { socket?.close() }
        socket = null
        queue.clear()
    }

    companion object {
        private val DISCOVER_BYTES = "MLAN_DISCOVER".toByteArray(Charsets.UTF_8)

        fun discoverServer(
            port: Int,
            onFound: (ip: String, hostname: String, port: Int) -> Unit,
            onTimeout: () -> Unit,
            onError: (String) -> Unit
        ) {
            Thread({
                var sock: DatagramSocket? = null
                try {
                    sock = DatagramSocket(null).apply {
                        reuseAddress = true
                        broadcast = true
                        soTimeout = 2000
                        bind(InetSocketAddress(0))
                    }
                    val bcast = InetAddress.getByName("255.255.255.255")
                    sock.send(DatagramPacket(DISCOVER_BYTES, DISCOVER_BYTES.size, bcast, port))

                    val buf = ByteArray(512)
                    val reply = DatagramPacket(buf, buf.size)
                    sock.receive(reply)
                    val msg = String(reply.data, 0, reply.length, Charsets.UTF_8)
                    if (msg.startsWith("MLAN_HERE:")) {
                        val parts = msg.split(":")
                        val hostname = parts.getOrNull(1) ?: "Desktop"
                        val foundPort = parts.getOrNull(2)?.toIntOrNull() ?: port
                        onFound(reply.address.hostAddress ?: "", hostname, foundPort)
                    } else {
                        onTimeout()
                    }
                } catch (_: java.net.SocketTimeoutException) {
                    onTimeout()
                } catch (e: Exception) {
                    onError(e.message ?: "Discovery failed")
                } finally {
                    runCatching { sock?.close() }
                }
            }, "MidiLanDiscover").start()
        }
    }
}
