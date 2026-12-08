"""Cross-platform MIDI output backend for Linux (ALSA), macOS (CoreMIDI), and Windows (WinMM)."""

import platform
import sys

try:
    from alsa_midi import AlsaMidiOut
except Exception:
    AlsaMidiOut = None

try:
    import rtmidi
except ImportError:
    rtmidi = None


class MidiOutputBackend:
    """Unified MIDI output interface across Linux, macOS, and Windows."""

    def __init__(self, port_index: int | None = None):
        self.system = platform.system()
        self.backend_name = "None"
        self.port_label = "Not connected"
        self._alsa = None
        self._rtmidi = None
        self._open(port_index)

    @staticmethod
    def list_ports() -> list[str]:
        system = platform.system()
        ports: list[str] = []
        if system == "Linux":
            ports.append("Virtual ALSA: MidiLAN Out (Built-in)")
        elif system == "Darwin":
            ports.append("Virtual CoreMIDI: MidiLAN Out")
        if rtmidi is not None:
            try:
                out = rtmidi.MidiOut()
                for name in out.get_ports():
                    ports.append(name)
                del out
            except Exception:
                pass
        if not ports:
            ports.append("Monitor Only (no MIDI driver found)")
        return ports

    def _open(self, port_index: int | None) -> None:
        # Linux default: zero-dependency native ALSA Sequencer virtual port
        if self.system == "Linux" and (port_index is None or port_index == 0) and AlsaMidiOut is not None:
            try:
                self._alsa = AlsaMidiOut("MidiLAN", "MidiLAN Out")
                self.backend_name = "ALSA Sequencer"
                self.port_label = f"MidiLAN Out ({self._alsa.alsa_address})"
                return
            except Exception:
                self._alsa = None

        # macOS / Windows / explicit rtmidi port
        if rtmidi is not None:
            try:
                out = rtmidi.MidiOut()
                avail = out.get_ports()

                if self.system == "Darwin" and (port_index is None or port_index == 0):
                    out.open_virtual_port("MidiLAN Out")
                    self._rtmidi = out
                    self.backend_name = "CoreMIDI"
                    self.port_label = "MidiLAN Out (Virtual)"
                    return

                # Adjust index offset when virtual port is item 0 on Linux/macOS
                offset = 1 if self.system in ("Linux", "Darwin") else 0
                idx = 0 if port_index is None else max(0, port_index - offset)

                if avail:
                    # On Windows, prefer loopMIDI / virtual MIDI port automatically on first start
                    if port_index is None and self.system == "Windows":
                        for i, name in enumerate(avail):
                            if "loopmidi" in name.lower() or "midilan" in name.lower():
                                idx = i
                                break
                    idx = min(idx, len(avail) - 1)
                    out.open_port(idx)
                    self._rtmidi = out
                    self.backend_name = "WinMM" if self.system == "Windows" else "RtMidi"
                    self.port_label = avail[idx]
                    return
                elif self.system != "Windows":
                    out.open_virtual_port("MidiLAN Out")
                    self._rtmidi = out
                    self.backend_name = "RtMidi Virtual"
                    self.port_label = "MidiLAN Out (Virtual)"
                    return
            except Exception as exc:
                self.backend_name = "Monitor Only"
                self.port_label = f"No MIDI output ({exc})"
                return

        self.backend_name = "Monitor Only"
        if self.system == "Windows":
            self.port_label = "Install loopMIDI + python-rtmidi"
        elif self.system == "Darwin":
            self.port_label = "Install python-rtmidi for CoreMIDI"
        else:
            self.port_label = "Monitor Only"

    def send_raw(self, data: bytes) -> None:
        if not data:
            return
        if self._alsa is not None:
            self._alsa.send_raw(data)
        elif self._rtmidi is not None:
            self._rtmidi.send_message(list(data))

    def panic(self) -> None:
        """Send All Sound Off (CC 120) and All Notes Off (CC 123) on all 16 MIDI channels."""
        for ch in range(16):
            self.send_raw(bytes([0xB0 | ch, 120, 0]))
            self.send_raw(bytes([0xB0 | ch, 123, 0]))

    def close(self) -> None:
        if self._alsa is not None:
            self._alsa.close()
            self._alsa = None
        if self._rtmidi is not None:
            try:
                self._rtmidi.close_port()
            except Exception:
                pass
            self._rtmidi = None
