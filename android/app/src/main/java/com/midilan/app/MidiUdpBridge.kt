package com.midilan.app

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency background UDP sender for raw MIDI packets and LAN discovery.
 */
class MidiUdpBridge(
    private val onPacketSent: (ByteArray) -> Unit,
    private val onError: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private val queue = LinkedBlockingQueue<ByteArray>(512)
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
                val sock = DatagramSocket()
                sock.trafficClass = 0x10 // IPTOS_LOWDELAY
                socket = sock

                while (running.get()) {
                    val data = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                    val addr = targetAddress ?: continue
                    val pkt = DatagramPacket(data, data.size, addr, targetPort)
                    sock.send(pkt)
                    onPacketSent(data)
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onError(e.message ?: "UDP send error")
                }
            } finally {
                socket?.close()
                socket = null
            }
        }, "MidiLanUdpSender").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun sendMidi(bytes: ByteArray) {
        if (!running.get() || bytes.isEmpty()) return
        if (!queue.offer(bytes)) {
            queue.poll()
            queue.offer(bytes)
        }
    }

    fun stop() {
        running.set(false)
        worker?.interrupt()
        worker?.join(500)
        worker = null
        socket?.close()
        socket = null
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
                        val hostname = parts.getOrNull(1) ?: "Ubuntu"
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
                    sock?.close()
                }
            }, "MidiLanDiscover").start()
        }
    }
}
