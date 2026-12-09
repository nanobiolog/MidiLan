package com.midilan.app

/**
 * Stateful MIDI 1.0 byte-stream framer.
 *
 * Splits concatenated USB-MIDI buffers into individual, self-contained MIDI messages,
 * expands Running Status bytes so every emitted packet begins with a valid status byte,
 * handles interleaved System Real-Time messages without corrupting in-progress messages,
 * and filters Active Sensing (0xFE) to prevent DAW dropouts over UDP.
 */
class MidiFramer(
    private val filterActiveSensing: Boolean = true,
    private val onMessage: (ByteArray) -> Unit
) {
    private var runningStatus: Int = 0
    private var currentStatus: Int = 0
    private var expectedDataBytes: Int = 0
    private var dataCount: Int = 0
    private val dataBuf = ByteArray(2)

    private var inSysEx: Boolean = false
    private val sysExBuf = ByteArray(MAX_SYSEX_BYTES)
    private var sysExLen: Int = 0

    @Synchronized
    fun parse(bytes: ByteArray, offset: Int = 0, count: Int = bytes.size - offset) {
        val end = (offset + count).coerceAtMost(bytes.size)
        for (i in offset until end) {
            processByte(bytes[i].toInt() and 0xFF)
        }
    }

    @Synchronized
    fun reset() {
        runningStatus = 0
        currentStatus = 0
        expectedDataBytes = 0
        dataCount = 0
        inSysEx = false
        sysExLen = 0
    }

    private fun processByte(b: Int) {
        // System Real-Time messages (0xF8..0xFF) are 1-byte and may appear anywhere
        // without affecting Running Status or any in-progress message.
        if (b >= 0xF8) {
            if (b == 0xFE && filterActiveSensing) return
            onMessage(byteArrayOf(b.toByte()))
            return
        }

        // Status byte (0x80..0xF7)
        if (b >= 0x80) {
            if (b == 0xF7) {
                // End of SysEx
                if (inSysEx) {
                    if (sysExLen < MAX_SYSEX_BYTES) {
                        sysExBuf[sysExLen++] = 0xF7.toByte()
                        onMessage(sysExBuf.copyOf(sysExLen))
                    }
                    inSysEx = false
                    sysExLen = 0
                }
                runningStatus = 0
                currentStatus = 0
                expectedDataBytes = 0
                dataCount = 0
                return
            }

            // Any other status byte aborts an open SysEx
            if (inSysEx) {
                inSysEx = false
                sysExLen = 0
            }

            if (b == 0xF0) {
                // Start of SysEx
                runningStatus = 0
                currentStatus = 0
                expectedDataBytes = 0
                dataCount = 0
                inSysEx = true
                sysExLen = 0
                sysExBuf[sysExLen++] = 0xF0.toByte()
                return
            }

            if (b >= 0xF1) {
                // System Common clears Running Status
                runningStatus = 0
                when (b) {
                    0xF1, 0xF3 -> {
                        currentStatus = b
                        expectedDataBytes = 1
                        dataCount = 0
                    }
                    0xF2 -> {
                        currentStatus = b
                        expectedDataBytes = 2
                        dataCount = 0
                    }
                    0xF6 -> {
                        currentStatus = 0
                        expectedDataBytes = 0
                        dataCount = 0
                        onMessage(byteArrayOf(0xF6.toByte()))
                    }
                    else -> {
                        // 0xF4, 0xF5 undefined
                        currentStatus = 0
                        expectedDataBytes = 0
                        dataCount = 0
                    }
                }
                return
            }

            // Channel Voice message (0x80..0xEF)
            runningStatus = b
            currentStatus = b
            expectedDataBytes = channelDataLength(b)
            dataCount = 0
            return
        }

        // Data byte (0x00..0x7F)
        if (inSysEx) {
            if (sysExLen < MAX_SYSEX_BYTES - 1) {
                sysExBuf[sysExLen++] = b.toByte()
            }
            return
        }

        // Apply Running Status if no active status is waiting for data
        if (currentStatus == 0) {
            if (runningStatus != 0) {
                currentStatus = runningStatus
                expectedDataBytes = channelDataLength(runningStatus)
                dataCount = 0
            } else {
                return
            }
        }

        if (expectedDataBytes > 0) {
            dataBuf[dataCount++] = b.toByte()
            if (dataCount >= expectedDataBytes) {
                val msg = if (expectedDataBytes == 1) {
                    byteArrayOf(currentStatus.toByte(), dataBuf[0])
                } else {
                    byteArrayOf(currentStatus.toByte(), dataBuf[0], dataBuf[1])
                }
                currentStatus = 0
                expectedDataBytes = 0
                dataCount = 0
                onMessage(msg)
            }
        }
    }

    private fun channelDataLength(status: Int): Int {
        return when (status and 0xF0) {
            0xC0, 0xD0 -> 1
            0x80, 0x90, 0xA0, 0xB0, 0xE0 -> 2
            else -> 0
        }
    }

    companion object {
        private const val MAX_SYSEX_BYTES = 512
    }
}
