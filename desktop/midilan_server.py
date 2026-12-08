#!/usr/bin/env python3
"""MidiLAN Desktop Receiver — receives UDP MIDI over LAN and outputs to ALSA Sequencer."""

import argparse
import queue
import socket
import sys
import threading
import time
import tkinter as tk
from tkinter import scrolledtext, ttk

from alsa_midi import AlsaMidiOut

DEFAULT_PORT = 5050
DISCOVERY_MAGIC = b"MLAN_DISCOVER"
NOTE_NAMES = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]


def note_name(note: int) -> str:
    octave = (note // 12) - 1
    return f"{NOTE_NAMES[note % 12]}{octave}"


def format_midi(data: bytes) -> str:
    if not data:
        return ""
    status = data[0]
    msg_type = status & 0xF0
    ch = (status & 0x0F) + 1

    if msg_type == 0x90 and len(data) >= 3:
        if data[2] == 0:
            return f"CH{ch:02d} Note Off {note_name(data[1])} ({data[1]})"
        return f"CH{ch:02d} Note On  {note_name(data[1])} ({data[1]}) vel={data[2]}"
    if msg_type == 0x80 and len(data) >= 3:
        return f"CH{ch:02d} Note Off {note_name(data[1])} ({data[1]})"
    if msg_type == 0xB0 and len(data) >= 3:
        return f"CH{ch:02d} CC #{data[1]} val={data[2]}"
    if msg_type == 0xE0 and len(data) >= 3:
        val = (data[2] << 7) | data[1]
        return f"CH{ch:02d} PitchBend {val - 8192}"
    if msg_type == 0xC0 and len(data) >= 2:
        return f"CH{ch:02d} Program {data[1]}"
    if msg_type == 0xD0 and len(data) >= 2:
        return f"CH{ch:02d} ChannelPressure {data[1]}"
    if msg_type == 0xA0 and len(data) >= 3:
        return f"CH{ch:02d} PolyAT {note_name(data[1])} val={data[2]}"
    return "HEX " + " ".join(f"{b:02X}" for b in data)


def get_lan_ips() -> list[str]:
    ips = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ips.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        hostname_ips = socket.gethostbyname_ex(socket.gethostname())[2]
        for ip in hostname_ips:
            if not ip.startswith("127.") and ip not in ips:
                ips.append(ip)
    except OSError:
        pass
    return ips or ["127.0.0.1"]


class MidiLanReceiver:
    """Background UDP server that forwards raw MIDI datagrams to ALSA."""

    def __init__(self, port: int, on_event=None, on_error=None):
        self.port = port
        self.on_event = on_event
        self.on_error = on_error
        self._stop_event = threading.Event()
        self._thread = None
        self._sock = None
        self.alsa = AlsaMidiOut("MidiLAN", "MidiLAN Out")

    def start(self) -> None:
        self._sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self._sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        self._sock.bind(("0.0.0.0", self.port))
        self._sock.settimeout(0.25)

        self._stop_event.clear()
        self._thread = threading.Thread(target=self._loop, daemon=True)
        self._thread.start()

    def _loop(self) -> None:
        hostname = socket.gethostname()
        while not self._stop_event.is_set():
            try:
                data, addr = self._sock.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError as exc:
                if not self._stop_event.is_set() and self.on_error:
                    self.on_error(str(exc))
                break

            if not data:
                continue

            if data.startswith(DISCOVERY_MAGIC):
                reply = f"MLAN_HERE:{hostname}:{self.port}".encode("utf-8")
                try:
                    self._sock.sendto(reply, addr)
                except OSError:
                    pass
                if self.on_event:
                    self.on_event(addr[0], None, "discovery")
                continue

            if data[0] >= 0x80:
                self.alsa.send_raw(data)
                if self.on_event:
                    self.on_event(addr[0], data, "midi")

    def send_test_note(self) -> None:
        self.alsa.send_raw(bytes([0x90, 60, 100]))
        threading.Timer(0.25, lambda: self.alsa.send_raw(bytes([0x80, 60, 0]))).start()

    def stop(self) -> None:
        self._stop_event.set()
        if self._sock:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None
        if self._thread:
            self._thread.join(timeout=1.0)
            self._thread = None
        if self.alsa:
            self.alsa.close()
            self.alsa = None


class MidiLanApp:
    """Tkinter GUI for the MidiLAN Ubuntu Desktop Receiver."""

    def __init__(self, root: tk.Tk, initial_port: int = DEFAULT_PORT):
        self.root = root
        self.root.title("MidiLAN — Ubuntu DAW Receiver")
        self.root.geometry("640x480")
        self.root.minsize(540, 400)
        self.root.configure(bg="#18181b")

        self.receiver: MidiLanReceiver | None = None
        self.event_queue: queue.Queue = queue.Queue()
        self.packet_count = 0
        self.last_peer = "None"

        self._build_ui(initial_port)
        self._start_server()
        self._poll_events()

        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

    def _build_ui(self, initial_port: int) -> None:
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("TFrame", background="#18181b")
        style.configure("TLabel", background="#18181b", foreground="#e4e4e7", font=("Sans", 10))
        style.configure("Header.TLabel", font=("Sans", 14, "bold"), foreground="#fafafa")
        style.configure("Muted.TLabel", foreground="#a1a1aa", font=("Sans", 9))

        main = ttk.Frame(self.root, padding=14)
        main.pack(fill=tk.BOTH, expand=True)

        # Header
        hdr = ttk.Frame(main)
        hdr.pack(fill=tk.X, pady=(0, 10))
        ttk.Label(hdr, text="MidiLAN Receiver", style="Header.TLabel").pack(side=tk.LEFT)
        self.status_lbl = tk.Label(
            hdr, text="● STOPPED", bg="#27272a", fg="#f87171",
            font=("Sans", 9, "bold"), padx=10, pady=3
        )
        self.status_lbl.pack(side=tk.RIGHT)

        # Network & ALSA info card
        info = tk.Frame(main, bg="#27272a", padx=12, pady=10)
        info.pack(fill=tk.X, pady=(0, 10))

        ips = ", ".join(get_lan_ips())
        tk.Label(
            info, text=f"LAN IP(s):  {ips}", bg="#27272a", fg="#38bdf8",
            font=("Monospace", 10, "bold"), anchor="w"
        ).pack(fill=tk.X)

        self.alsa_lbl = tk.Label(
            info, text="ALSA Port:  Not started", bg="#27272a", fg="#a1a1aa",
            font=("Monospace", 9), anchor="w"
        )
        self.alsa_lbl.pack(fill=tk.X, pady=(3, 0))

        self.peer_lbl = tk.Label(
            info, text="Phone Peer: None   |   Packets: 0", bg="#27272a", fg="#d4d4d8",
            font=("Monospace", 9), anchor="w"
        )
        self.peer_lbl.pack(fill=tk.X, pady=(3, 0))

        # Controls row
        ctrl = ttk.Frame(main)
        ctrl.pack(fill=tk.X, pady=(0, 10))

        ttk.Label(ctrl, text="UDP Port:").pack(side=tk.LEFT, padx=(0, 6))
        self.port_var = tk.StringVar(value=str(initial_port))
        self.port_entry = tk.Entry(
            ctrl, textvariable=self.port_var, width=8,
            bg="#27272a", fg="#fafafa", insertbackground="#fafafa",
            relief=tk.FLAT, font=("Monospace", 10)
        )
        self.port_entry.pack(side=tk.LEFT, padx=(0, 10), ipady=3)

        self.toggle_btn = tk.Button(
            ctrl, text="Stop Server", command=self._toggle_server,
            bg="#dc2626", fg="#ffffff", relief=tk.FLAT, padx=12, pady=4,
            font=("Sans", 9, "bold"), cursor="hand2"
        )
        self.toggle_btn.pack(side=tk.LEFT, padx=(0, 8))

        self.test_btn = tk.Button(
            ctrl, text="Send Test Note (C4)", command=self._send_test_note,
            bg="#2563eb", fg="#ffffff", relief=tk.FLAT, padx=12, pady=4,
            font=("Sans", 9, "bold"), cursor="hand2"
        )
        self.test_btn.pack(side=tk.LEFT)

        tk.Button(
            ctrl, text="Clear Log", command=self._clear_log,
            bg="#3f3f46", fg="#e4e4e7", relief=tk.FLAT, padx=10, pady=4,
            font=("Sans", 9), cursor="hand2"
        ).pack(side=tk.RIGHT)

        # MIDI Monitor
        ttk.Label(main, text="Live MIDI Monitor", style="Muted.TLabel").pack(anchor="w", pady=(0, 4))
        self.log_box = scrolledtext.ScrolledText(
            main, bg="#09090b", fg="#4ade80", insertbackground="#4ade80",
            font=("Monospace", 9), relief=tk.FLAT, state=tk.DISABLED
        )
        self.log_box.pack(fill=tk.BOTH, expand=True)

        ttk.Label(
            main,
            text="Tip: In your DAW (Ardour, Reaper, Bitwig, LMMS), select 'MidiLAN Out' as MIDI input.",
            style="Muted.TLabel"
        ).pack(anchor="w", pady=(6, 0))

    def _log(self, msg: str) -> None:
        ts = time.strftime("%H:%M:%S")
        self.log_box.configure(state=tk.NORMAL)
        self.log_box.insert(tk.END, f"[{ts}] {msg}\n")
        if int(self.log_box.index("end-1c").split(".")[0]) > 400:
            self.log_box.delete("1.0", "100.0")
        self.log_box.see(tk.END)
        self.log_box.configure(state=tk.DISABLED)

    def _clear_log(self) -> None:
        self.log_box.configure(state=tk.NORMAL)
        self.log_box.delete("1.0", tk.END)
        self.log_box.configure(state=tk.DISABLED)

    def _toggle_server(self) -> None:
        if self.receiver:
            self._stop_server()
        else:
            self._start_server()

    def _start_server(self) -> None:
        try:
            port = int(self.port_var.get().strip())
            if not (1 <= port <= 65535):
                raise ValueError
        except ValueError:
            self._log("ERROR: Invalid UDP port (must be 1-65535).")
            return

        try:
            self.receiver = MidiLanReceiver(
                port,
                on_event=lambda ip, data, kind: self.event_queue.put((kind, ip, data)),
                on_error=lambda err: self.event_queue.put(("error", "", err)),
            )
            self.receiver.start()
        except Exception as exc:
            self.receiver = None
            self._log(f"ERROR starting server: {exc}")
            return

        self.status_lbl.configure(text="● LISTENING", fg="#4ade80")
        self.alsa_lbl.configure(
            text=f"ALSA Port:  MidiLAN Out ({self.receiver.alsa.alsa_address})", fg="#4ade80"
        )
        self.toggle_btn.configure(text="Stop Server", bg="#dc2626")
        self.port_entry.configure(state=tk.DISABLED)
        self.test_btn.configure(state=tk.NORMAL)
        self._log(f"Listening on UDP 0.0.0.0:{port} -> ALSA {self.receiver.alsa.alsa_address}")

    def _stop_server(self) -> None:
        if self.receiver:
            self.receiver.stop()
            self.receiver = None
        self.status_lbl.configure(text="● STOPPED", fg="#f87171")
        self.alsa_lbl.configure(text="ALSA Port:  Stopped", fg="#a1a1aa")
        self.toggle_btn.configure(text="Start Server", bg="#16a34a")
        self.port_entry.configure(state=tk.NORMAL)
        self.test_btn.configure(state=tk.DISABLED)
        self._log("Server stopped.")

    def _send_test_note(self) -> None:
        if self.receiver:
            self.receiver.send_test_note()
            self._log("Sent Test Note: CH01 Note On C4 (60) vel=100")

    def _poll_events(self) -> None:
        try:
            while True:
                kind, ip, payload = self.event_queue.get_nowait()
                if kind == "midi":
                    self.packet_count += 1
                    self.last_peer = ip
                    self.peer_lbl.configure(
                        text=f"Phone Peer: {self.last_peer}   |   Packets: {self.packet_count}"
                    )
                    self._log(f"{ip} -> {format_midi(payload)}")
                elif kind == "discovery":
                    self.last_peer = ip
                    self.peer_lbl.configure(
                        text=f"Phone Peer: {self.last_peer}   |   Packets: {self.packet_count}"
                    )
                    self._log(f"Discovery ping from {ip} (replied)")
                elif kind == "error":
                    self._log(f"Socket error: {payload}")
        except queue.Empty:
            pass
        self.root.after(25, self._poll_events)

    def _on_close(self) -> None:
        self._stop_server()
        self.root.destroy()


def main() -> None:
    parser = argparse.ArgumentParser(description="MidiLAN Ubuntu DAW Receiver")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="UDP port (default: 5050)")
    parser.add_argument("--headless", action="store_true", help="Run without GUI")
    args = parser.parse_args()

    if args.headless:
        def on_ev(ip, data, kind):
            if kind == "midi":
                print(f"[{ip}] {format_midi(data)}", flush=True)
            elif kind == "discovery":
                print(f"[{ip}] Discovery ping", flush=True)

        srv = MidiLanReceiver(args.port, on_event=on_ev, on_error=print)
        srv.start()
        print(f"MidiLAN headless listening on UDP {args.port}, ALSA {srv.alsa.alsa_address}")
        try:
            while True:
                time.sleep(1)
        except KeyboardInterrupt:
            srv.stop()
            sys.exit(0)
    else:
        root = tk.Tk()
        MidiLanApp(root, initial_port=args.port)
        root.mainloop()


if __name__ == "__main__":
    main()
