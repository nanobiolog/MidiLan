#!/usr/bin/env python3
"""MidiLAN Desktop Receiver — Cross-platform UDP MIDI receiver with Studio GUI & Digital Keyboard."""

import argparse
import os
import queue
import socket
import sys
import threading
import time
import tkinter as tk
import webbrowser
from tkinter import scrolledtext, ttk

from donations import BUY_ME_A_COFFEE_URL, CRYPTO_WALLETS, GITHUB_REPO_URL, GITHUB_SPONSORS_URL
from midi_backend import MidiOutputBackend

APP_VERSION = "1.1.12"
DEFAULT_PORT = 5050
DISCOVERY_MAGIC = b"MLAN_DISCOVER"
NOTE_NAMES = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]

# QWERTY -> semitone offset from base octave
QWERTY_MAP = {
    "a": 0, "w": 1, "s": 2, "e": 3, "d": 4, "f": 5, "t": 6,
    "g": 7, "y": 8, "h": 9, "u": 10, "j": 11, "k": 12, "o": 13,
    "l": 14, "p": 15, "semicolon": 16,
}


def resource_path(rel_path: str) -> str:
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    candidates = [
        os.path.join(base, rel_path),
        os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", rel_path),
        os.path.join(os.path.dirname(os.path.abspath(__file__)), rel_path),
    ]
    for path in candidates:
        if os.path.exists(path):
            return path
    return candidates[0]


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
            return f"CH{ch:02d} Note Off {note_name(data[1]):<3} ({data[1]:3d})"
        return f"CH{ch:02d} Note On  {note_name(data[1]):<3} ({data[1]:3d}) vel={data[2]:3d}"
    if msg_type == 0x80 and len(data) >= 3:
        return f"CH{ch:02d} Note Off {note_name(data[1]):<3} ({data[1]:3d})"
    if msg_type == 0xB0 and len(data) >= 3:
        if data[1] == 64:
            state = "ON" if data[2] >= 64 else "OFF"
            return f"CH{ch:02d} Sustain  {state:<3} ({data[2]:3d})"
        return f"CH{ch:02d} CC #{data[1]:3d} val={data[2]:3d}"
    if msg_type == 0xE0 and len(data) >= 3:
        val = (data[2] << 7) | data[1]
        return f"CH{ch:02d} PitchBend {val - 8192:+d}"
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


class MidiStreamParser:
    """Splits raw UDP MIDI payloads into complete single MIDI messages with Running Status support."""

    def __init__(self, filter_active_sensing: bool = True):
        self.filter_active_sensing = filter_active_sensing
        self._running_status = 0

    @staticmethod
    def _channel_data_len(status: int) -> int:
        msg_type = status & 0xF0
        if msg_type in (0xC0, 0xD0):
            return 1
        if msg_type in (0x80, 0x90, 0xA0, 0xB0, 0xE0):
            return 2
        return 0

    def parse(self, data: bytes) -> list[bytes]:
        messages: list[bytes] = []
        i = 0
        n = len(data)
        while i < n:
            b = data[i]
            # System Real-Time (0xF8..0xFF)
            if b >= 0xF8:
                if not (b == 0xFE and self.filter_active_sensing):
                    messages.append(bytes([b]))
                i += 1
                continue

            # SysEx (0xF0 ... 0xF7)
            if b == 0xF0:
                self._running_status = 0
                end = data.find(b"\xF7", i + 1)
                if end == -1:
                    break
                messages.append(data[i:end + 1])
                i = end + 1
                continue

            # System Common (0xF1..0xF7)
            if b >= 0xF1:
                self._running_status = 0
                if b in (0xF1, 0xF3):
                    if i + 1 < n and data[i + 1] < 0x80:
                        messages.append(data[i:i + 2])
                        i += 2
                    else:
                        i += 1
                elif b == 0xF2:
                    if i + 2 < n and data[i + 1] < 0x80 and data[i + 2] < 0x80:
                        messages.append(data[i:i + 3])
                        i += 3
                    else:
                        i += 1
                elif b == 0xF6:
                    messages.append(bytes([b]))
                    i += 1
                else:
                    i += 1
                continue

            # Channel Voice status byte (0x80..0xEF)
            if b >= 0x80:
                self._running_status = b
                dlen = self._channel_data_len(b)
                if i + dlen < n:
                    payload = data[i + 1:i + 1 + dlen]
                    if all(x < 0x80 for x in payload):
                        messages.append(bytes([b]) + payload)
                        i += 1 + dlen
                        continue
                i += 1
                continue

            # Data byte (< 0x80): apply Running Status if available
            if self._running_status != 0:
                dlen = self._channel_data_len(self._running_status)
                if i + dlen <= n:
                    payload = data[i:i + dlen]
                    if all(x < 0x80 for x in payload):
                        messages.append(bytes([self._running_status]) + payload)
                        i += dlen
                        continue
            i += 1
        return messages


class MidiProcessor:
    """Applies transpose, channel remap, and velocity scaling to MIDI messages."""

    def __init__(self):
        self.transpose = 0
        self.channel_override: int | None = None  # None = pass-through, 0..15 = force channel
        self.velocity_scale = 1.0

    def process(self, data: bytes) -> bytes:
        if not data or data[0] < 0x80 or data[0] >= 0xF0:
            return data
        out = bytearray(data)
        msg_type = out[0] & 0xF0
        if self.channel_override is not None:
            out[0] = msg_type | (self.channel_override & 0x0F)

        if msg_type in (0x80, 0x90, 0xA0) and len(out) >= 3:
            if self.transpose != 0:
                out[1] = max(0, min(127, out[1] + self.transpose))
            if msg_type == 0x90 and out[2] > 0 and self.velocity_scale != 1.0:
                out[2] = max(1, min(127, int(round(out[2] * self.velocity_scale))))
        return bytes(out)


class MidiLanReceiver:
    """Background UDP server that forwards raw MIDI datagrams to the selected MIDI backend."""

    def __init__(self, port: int, port_index: int | None = None, processor: MidiProcessor | None = None,
                 on_event=None, on_error=None):
        self.port = port
        self.processor = processor or MidiProcessor()
        self.on_event = on_event
        self.on_error = on_error
        self._stop_event = threading.Event()
        self._thread = None
        self._sock = None
        self._parser = MidiStreamParser(filter_active_sensing=True)
        self.midi = MidiOutputBackend(port_index=port_index)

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

            for msg in self._parser.parse(data):
                try:
                    processed = self.processor.process(msg)
                    self.midi.send_raw(processed)
                    if self.on_event:
                        self.on_event(addr[0], processed, "midi")
                except Exception as exc:
                    if self.on_error:
                        self.on_error(f"MIDI send error: {exc}")

    def send_local(self, data: bytes) -> None:
        if self.midi:
            self.midi.send_raw(data)

    def panic(self) -> None:
        if self.midi:
            self.midi.panic()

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
        if self.midi:
            self.midi.close()
            self.midi = None


class PianoKeyboardWidget(tk.Canvas):
    """Interactive 2-octave clickable + QWERTY digital piano keyboard."""

    WHITE_OFFSETS = [0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23, 24]
    BLACK_POSITIONS = [
        (1, 0.65), (3, 1.65), (6, 3.65), (8, 4.65), (10, 5.65),
        (13, 7.65), (15, 8.65), (18, 10.65), (20, 11.65), (22, 12.65),
    ]

    def __init__(self, parent, on_note_on, on_note_off, **kwargs):
        super().__init__(parent, height=120, bg="#09090b", highlightthickness=0, **kwargs)
        self.on_note_on = on_note_on
        self.on_note_off = on_note_off
        self.base_octave = 4  # C4 = 60
        self._key_rects: dict[int, int] = {}
        self._item_to_note: dict[int, int] = {}
        self._is_black: dict[int, bool] = {}
        self._active_notes: set[int] = set()
        self._mouse_note: int | None = None

        self.bind("<Configure>", lambda _e: self._draw_keys())
        self.bind("<ButtonPress-1>", self._on_press)
        self.bind("<B1-Motion>", self._on_drag)
        self.bind("<ButtonRelease-1>", self._on_release)

    def set_octave(self, octave: int) -> None:
        self.release_all()
        self.base_octave = max(1, min(6, octave))
        self._draw_keys()

    def _base_midi(self) -> int:
        return (self.base_octave + 1) * 12

    def _draw_keys(self) -> None:
        self.delete("all")
        self._key_rects.clear()
        self._item_to_note.clear()
        self._is_black.clear()

        w = max(self.winfo_width(), 600)
        h = max(self.winfo_height(), 110)
        num_white = len(self.WHITE_OFFSETS)
        kw = w / num_white
        base = self._base_midi()

        # Draw white keys first
        for i, offset in enumerate(self.WHITE_OFFSETS):
            note = base + offset
            x1 = i * kw + 1
            x2 = (i + 1) * kw - 1
            fill = "#38bdf8" if note in self._active_notes else "#f8fafc"
            rect = self.create_rectangle(x1, 2, x2, h - 2, fill=fill, outline="#334155", width=1)
            self._key_rects[note] = rect
            self._item_to_note[rect] = note
            self._is_black[note] = False
            if offset % 12 == 0:
                lbl = self.create_text(
                    (x1 + x2) / 2, h - 14, text=note_name(note),
                    fill="#334155", font=("Sans", 8, "bold")
                )
                self._item_to_note[lbl] = note

        # Draw black keys on top
        bw = kw * 0.62
        bh = h * 0.60
        for offset, pos in self.BLACK_POSITIONS:
            note = base + offset
            x1 = pos * kw
            x2 = x1 + bw
            fill = "#34d399" if note in self._active_notes else "#0f172a"
            rect = self.create_rectangle(x1, 2, x2, bh, fill=fill, outline="#1e293b", width=1)
            self._key_rects[note] = rect
            self._item_to_note[rect] = note
            self._is_black[note] = True

    def highlight_note(self, note: int, active: bool) -> None:
        if active:
            self._active_notes.add(note)
        else:
            self._active_notes.discard(note)
        rect = self._key_rects.get(note)
        if rect is not None:
            is_black = self._is_black.get(note, False)
            if active:
                color = "#34d399" if is_black else "#38bdf8"
            else:
                color = "#0f172a" if is_black else "#f8fafc"
            self.itemconfig(rect, fill=color)

    def _note_at(self, x: int, y: int) -> int | None:
        items = self.find_overlapping(x, y, x, y)
        if not items:
            return None
        # Topmost item wins (black keys sit above white keys)
        for item in reversed(items):
            if item in self._item_to_note:
                return self._item_to_note[item]
        return None

    def _on_press(self, event) -> None:
        note = self._note_at(event.x, event.y)
        if note is not None:
            self._mouse_note = note
            self.highlight_note(note, True)
            self.on_note_on(note)

    def _on_drag(self, event) -> None:
        note = self._note_at(event.x, event.y)
        if note != self._mouse_note:
            if self._mouse_note is not None:
                self.highlight_note(self._mouse_note, False)
                self.on_note_off(self._mouse_note)
            self._mouse_note = note
            if note is not None:
                self.highlight_note(note, True)
                self.on_note_on(note)

    def _on_release(self, _event) -> None:
        if self._mouse_note is not None:
            self.highlight_note(self._mouse_note, False)
            self.on_note_off(self._mouse_note)
            self._mouse_note = None

    def release_all(self) -> None:
        for note in list(self._active_notes):
            self.highlight_note(note, False)
            self.on_note_off(note)
        self._mouse_note = None


class StudioButton(tk.Label):
    """Cross-platform colored button (fixes macOS Aqua ignoring tk.Button bg color)."""

    def __init__(self, parent, text: str, command, bg: str = "#334155", fg: str = "#f8fafc",
                 padx: int = 10, pady: int = 4, font=("Sans", 9, "bold"), **kwargs):
        super().__init__(
            parent, text=text, bg=bg, fg=fg, padx=padx, pady=pady,
            font=font, cursor="hand2", relief=tk.FLAT, bd=0, **kwargs
        )
        self._command = command
        self._enabled = True
        self._bg = bg
        self.bind("<Button-1>", self._on_click)
        self.bind("<Enter>", self._on_enter)
        self.bind("<Leave>", self._on_leave)

    def _on_click(self, _event) -> None:
        if self._enabled and self._command:
            self._command()

    def _on_enter(self, _event) -> None:
        if self._enabled:
            super().configure(relief=tk.RAISED)

    def _on_leave(self, _event) -> None:
        super().configure(relief=tk.FLAT)

    def configure(self, cnf=None, **kw):
        if "bg" in kw:
            self._bg = kw["bg"]
        if "state" in kw:
            st = kw.pop("state")
            self._enabled = (st != tk.DISABLED)
            kw["cursor"] = "hand2" if self._enabled else "arrow"
        return super().configure(cnf, **kw)

    config = configure


class MidiLanApp:
    """Studio Tkinter GUI for the MidiLAN Cross-Platform Desktop Receiver."""

    def __init__(self, root: tk.Tk, initial_port: int = DEFAULT_PORT):
        self.root = root
        self.root.title(f"MidiLAN v{APP_VERSION} — Studio MIDI Receiver")
        self.root.geometry("820x660")
        self.root.minsize(720, 560)
        self.root.configure(bg="#0f172a")

        self._set_icon()

        self.processor = MidiProcessor()
        self.receiver: MidiLanReceiver | None = None
        self.event_queue: queue.Queue = queue.Queue()
        self.packet_count = 0
        self.pps_window = 0
        self.last_pps_time = time.monotonic()
        self.last_peer = "Waiting..."
        self._qwerty_pressed: dict[str, int] = {}
        self._sustain_on = False
        self._led_timer = None

        self._build_ui(initial_port)
        self._bind_qwerty()
        self._start_server()
        self._poll_events()

        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

    def _set_icon(self) -> None:
        icon_file = resource_path(os.path.join("assets", "midilan-icon.png"))
        if os.path.exists(icon_file):
            try:
                self._icon_img = tk.PhotoImage(file=icon_file)
                self.root.iconphoto(True, self._icon_img)
            except Exception:
                pass

    def _build_ui(self, initial_port: int) -> None:
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("TFrame", background="#0f172a")
        style.configure("Card.TFrame", background="#1e293b")
        style.configure("TLabel", background="#0f172a", foreground="#e2e8f0", font=("Sans", 10))
        style.configure("Header.TLabel", font=("Sans", 15, "bold"), foreground="#f8fafc", background="#0f172a")
        style.configure("Muted.TLabel", foreground="#94a3b8", font=("Sans", 9), background="#0f172a")
        style.configure("TCombobox", fieldbackground="#0f172a", background="#334155", foreground="#f8fafc")
        style.map(
            "TCombobox",
            fieldbackground=[("readonly", "#0f172a"), ("disabled", "#1e293b")],
            foreground=[("readonly", "#f8fafc"), ("disabled", "#94a3b8")],
            selectbackground=[("readonly", "#0f172a")],
            selectforeground=[("readonly", "#f8fafc")],
        )

        main = ttk.Frame(self.root, padding=14)
        main.pack(fill=tk.BOTH, expand=True)

        # Header Bar
        hdr = ttk.Frame(main)
        hdr.pack(fill=tk.X, pady=(0, 10))

        ttk.Label(hdr, text="MidiLAN Receiver", style="Header.TLabel").pack(side=tk.LEFT)
        ttk.Label(hdr, text=f"v{APP_VERSION}", style="Muted.TLabel").pack(side=tk.LEFT, padx=(8, 0), pady=(4, 0))

        StudioButton(
            hdr, text="♥ Support / Donate", command=self._open_donate_dialog,
            bg="#f59e0b", fg="#09090b", padx=10, pady=4,
            font=("Sans", 9, "bold")
        ).pack(side=tk.RIGHT, padx=(8, 0))

        self.status_lbl = tk.Label(
            hdr, text="● STOPPED", bg="#1e293b", fg="#f87171",
            font=("Sans", 9, "bold"), padx=10, pady=3
        )
        self.status_lbl.pack(side=tk.RIGHT)

        self.led_lbl = tk.Label(
            hdr, text=" MIDI ", bg="#1e293b", fg="#475569",
            font=("Monospace", 9, "bold"), padx=6, pady=3
        )
        self.led_lbl.pack(side=tk.RIGHT, padx=(0, 8))

        # Connection & Backend Card
        info = tk.Frame(main, bg="#1e293b", padx=12, pady=10)
        info.pack(fill=tk.X, pady=(0, 10))

        ips = ", ".join(get_lan_ips())
        top_row = tk.Frame(info, bg="#1e293b")
        top_row.pack(fill=tk.X)
        tk.Label(
            top_row, text=f"LAN IP: {ips}", bg="#1e293b", fg="#38bdf8",
            font=("Monospace", 10, "bold"), anchor="w"
        ).pack(side=tk.LEFT)

        self.peer_lbl = tk.Label(
            top_row, text="Phone: Waiting...  |  0 pkts (0/s)", bg="#1e293b", fg="#cbd5e1",
            font=("Monospace", 9), anchor="e"
        )
        self.peer_lbl.pack(side=tk.RIGHT)

        # Port & MIDI Output Row
        port_row = tk.Frame(info, bg="#1e293b")
        port_row.pack(fill=tk.X, pady=(8, 0))

        tk.Label(port_row, text="UDP Port:", bg="#1e293b", fg="#cbd5e1", font=("Sans", 9)).pack(side=tk.LEFT)
        self.port_var = tk.StringVar(value=str(initial_port))
        self.port_entry = tk.Entry(
            port_row, textvariable=self.port_var, width=7,
            bg="#0f172a", fg="#f8fafc", insertbackground="#f8fafc",
            relief=tk.FLAT, font=("Monospace", 10)
        )
        self.port_entry.pack(side=tk.LEFT, padx=(6, 12), ipady=2)

        tk.Label(port_row, text="MIDI Out:", bg="#1e293b", fg="#cbd5e1", font=("Sans", 9)).pack(side=tk.LEFT)
        self.ports_list = MidiOutputBackend.list_ports()
        self.midi_port_var = tk.StringVar(value=self.ports_list[0])
        self.port_combo = ttk.Combobox(
            port_row, textvariable=self.midi_port_var, values=self.ports_list,
            state="readonly", width=30
        )
        self.port_combo.pack(side=tk.LEFT, padx=(6, 6))

        StudioButton(
            port_row, text="↻", command=self._refresh_midi_ports,
            bg="#334155", fg="#f8fafc", padx=8, pady=3
        ).pack(side=tk.LEFT, padx=(0, 8))

        self.toggle_btn = StudioButton(
            port_row, text="Stop", command=self._toggle_server,
            bg="#dc2626", fg="#ffffff", padx=12, pady=4,
            font=("Sans", 9, "bold")
        )
        self.toggle_btn.pack(side=tk.RIGHT)

        self.backend_lbl = tk.Label(
            info, text="Backend: Not started", bg="#1e293b", fg="#94a3b8",
            font=("Monospace", 9), anchor="w"
        )
        self.backend_lbl.pack(fill=tk.X, pady=(6, 0))

        # MIDI Tools Bar (Transpose, Channel, Velocity Scale, Panic)
        tools = tk.Frame(main, bg="#1e293b", padx=12, pady=8)
        tools.pack(fill=tk.X, pady=(0, 10))

        tk.Label(tools, text="Transpose:", bg="#1e293b", fg="#cbd5e1", font=("Sans", 9)).pack(side=tk.LEFT)
        self.transpose_var = tk.IntVar(value=0)
        tk.Spinbox(
            tools, from_=-24, to=24, textvariable=self.transpose_var, width=4,
            command=self._sync_processor, bg="#0f172a", fg="#f8fafc",
            buttonbackground="#334155", relief=tk.FLAT
        ).pack(side=tk.LEFT, padx=(4, 14))
        self.transpose_var.trace_add("write", lambda *_: self._sync_processor())

        tk.Label(tools, text="Channel:", bg="#1e293b", fg="#cbd5e1", font=("Sans", 9)).pack(side=tk.LEFT)
        ch_choices = ["Pass-Through"] + [f"Ch {i}" for i in range(1, 17)]
        self.ch_var = tk.StringVar(value="Pass-Through")
        ch_box = ttk.Combobox(tools, textvariable=self.ch_var, values=ch_choices, state="readonly", width=13)
        ch_box.pack(side=tk.LEFT, padx=(4, 14))
        ch_box.bind("<<ComboboxSelected>>", lambda _e: self._sync_processor())

        tk.Label(tools, text="Vel %:", bg="#1e293b", fg="#cbd5e1", font=("Sans", 9)).pack(side=tk.LEFT)
        self.vel_scale_var = tk.IntVar(value=100)
        tk.Scale(
            tools, from_=50, to=150, orient=tk.HORIZONTAL, variable=self.vel_scale_var,
            length=90, showvalue=True, bg="#1e293b", fg="#e2e8f0",
            troughcolor="#0f172a", highlightthickness=0, command=lambda _v: self._sync_processor()
        ).pack(side=tk.LEFT, padx=(4, 10))

        StudioButton(
            tools, text="PANIC (All Notes Off)", command=self._panic,
            bg="#b91c1c", fg="#ffffff", padx=10, pady=4,
            font=("Sans", 9, "bold")
        ).pack(side=tk.RIGHT)

        # Digital Keyboard Card
        kb_card = tk.Frame(main, bg="#1e293b", padx=12, pady=10)
        kb_card.pack(fill=tk.X, pady=(0, 10))

        kb_hdr = tk.Frame(kb_card, bg="#1e293b")
        kb_hdr.pack(fill=tk.X, pady=(0, 6))

        tk.Label(
            kb_hdr, text="Digital Test Keyboard (Click or use A-K / W-P keys)",
            bg="#1e293b", fg="#e2e8f0", font=("Sans", 9, "bold")
        ).pack(side=tk.LEFT)

        self.sustain_btn = StudioButton(
            kb_hdr, text="Sustain: OFF", command=self._toggle_sustain,
            bg="#334155", fg="#e2e8f0", padx=8, pady=3,
            font=("Sans", 8, "bold")
        )
        self.sustain_btn.pack(side=tk.RIGHT, padx=(6, 0))

        self.kb_vel_var = tk.IntVar(value=100)
        tk.Scale(
            kb_hdr, from_=20, to=127, orient=tk.HORIZONTAL, variable=self.kb_vel_var,
            length=80, showvalue=False, bg="#1e293b", troughcolor="#0f172a", highlightthickness=0
        ).pack(side=tk.RIGHT, padx=(4, 8))
        tk.Label(kb_hdr, text="Key Vel:", bg="#1e293b", fg="#94a3b8", font=("Sans", 8)).pack(side=tk.RIGHT)

        StudioButton(
            kb_hdr, text="Oct +", command=lambda: self._shift_octave(1),
            bg="#334155", fg="#f8fafc", padx=8, pady=2, font=("Sans", 8, "bold")
        ).pack(side=tk.RIGHT, padx=(4, 8))
        self.oct_lbl = tk.Label(kb_hdr, text="C4", bg="#1e293b", fg="#38bdf8", font=("Monospace", 9, "bold"))
        self.oct_lbl.pack(side=tk.RIGHT, padx=4)
        StudioButton(
            kb_hdr, text="Oct -", command=lambda: self._shift_octave(-1),
            bg="#334155", fg="#f8fafc", padx=8, pady=2, font=("Sans", 8, "bold")
        ).pack(side=tk.RIGHT)

        self.piano = PianoKeyboardWidget(kb_card, self._local_note_on, self._local_note_off)
        self.piano.pack(fill=tk.X)

        # Live MIDI Monitor
        mon_hdr = ttk.Frame(main)
        mon_hdr.pack(fill=tk.X, pady=(0, 4))
        ttk.Label(mon_hdr, text="Live MIDI Monitor", style="Muted.TLabel").pack(side=tk.LEFT)
        StudioButton(
            mon_hdr, text="Clear Log", command=self._clear_log,
            bg="#334155", fg="#e2e8f0", padx=8, pady=2, font=("Sans", 8)
        ).pack(side=tk.RIGHT)

        self.log_box = scrolledtext.ScrolledText(
            main, bg="#020617", fg="#4ade80", insertbackground="#4ade80",
            font=("Monospace", 9), relief=tk.FLAT, state=tk.DISABLED, height=9
        )
        self.log_box.pack(fill=tk.BOTH, expand=True)

    def _bind_qwerty(self) -> None:
        self.root.bind("<KeyPress>", self._on_key_press)
        self.root.bind("<KeyRelease>", self._on_key_release)

    def _on_key_press(self, event) -> None:
        if isinstance(self.root.focus_get(), (tk.Entry, tk.Spinbox)):
            return
        ks = event.keysym.lower()
        if ks in QWERTY_MAP and ks not in self._qwerty_pressed:
            note = (self.piano.base_octave + 1) * 12 + QWERTY_MAP[ks]
            self._qwerty_pressed[ks] = note
            self.piano.highlight_note(note, True)
            self._local_note_on(note)

    def _on_key_release(self, event) -> None:
        ks = event.keysym.lower()
        note = self._qwerty_pressed.pop(ks, None)
        if note is not None:
            self.piano.highlight_note(note, False)
            self._local_note_off(note)

    def _local_channel(self) -> int:
        val = self.ch_var.get()
        if val.startswith("Ch "):
            return int(val.split()[1]) - 1
        return 0

    def _local_note_on(self, note: int) -> None:
        vel = self.kb_vel_var.get()
        ch = self._local_channel()
        msg = bytes([0x90 | ch, max(0, min(127, note)), vel])
        if self.receiver:
            self.receiver.send_local(msg)
        self._flash_led()
        self._log(f"LOCAL -> {format_midi(msg)}")

    def _local_note_off(self, note: int) -> None:
        ch = self._local_channel()
        msg = bytes([0x80 | ch, max(0, min(127, note)), 0])
        if self.receiver:
            self.receiver.send_local(msg)

    def _toggle_sustain(self) -> None:
        self._sustain_on = not self._sustain_on
        val = 127 if self._sustain_on else 0
        ch = self._local_channel()
        msg = bytes([0xB0 | ch, 64, val])
        if self.receiver:
            self.receiver.send_local(msg)
        self.sustain_btn.configure(
            text=f"Sustain: {'ON' if self._sustain_on else 'OFF'}",
            bg="#2563eb" if self._sustain_on else "#334155",
        )
        self._log(f"LOCAL -> {format_midi(msg)}")

    def _shift_octave(self, delta: int) -> None:
        self.piano.set_octave(self.piano.base_octave + delta)
        self.oct_lbl.configure(text=f"C{self.piano.base_octave}")

    def _sync_processor(self) -> None:
        try:
            self.processor.transpose = int(self.transpose_var.get())
        except Exception:
            self.processor.transpose = 0
        ch = self.ch_var.get()
        self.processor.channel_override = int(ch.split()[1]) - 1 if ch.startswith("Ch ") else None
        self.processor.velocity_scale = self.vel_scale_var.get() / 100.0

    def _panic(self) -> None:
        self.piano.release_all()
        if self._sustain_on:
            self._toggle_sustain()
        if self.receiver:
            self.receiver.panic()
        self._log("PANIC: Sent All Sound Off + All Notes Off on channels 1-16.")

    def _refresh_midi_ports(self) -> None:
        self.ports_list = MidiOutputBackend.list_ports()
        self.port_combo.configure(values=self.ports_list)
        if self.midi_port_var.get() not in self.ports_list:
            self.midi_port_var.set(self.ports_list[0])
        self._log(f"Refreshed MIDI ports ({len(self.ports_list)} found).")

    def _flash_led(self) -> None:
        self.led_lbl.configure(bg="#065f46", fg="#34d399")
        if self._led_timer is not None:
            self.root.after_cancel(self._led_timer)
        self._led_timer = self.root.after(120, lambda: self.led_lbl.configure(bg="#1e293b", fg="#475569"))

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
            self._log("ERROR: Invalid UDP port (1-65535).")
            return

        port_idx = self.ports_list.index(self.midi_port_var.get()) if self.midi_port_var.get() in self.ports_list else 0
        self._sync_processor()

        try:
            self.receiver = MidiLanReceiver(
                port=port,
                port_index=port_idx,
                processor=self.processor,
                on_event=lambda ip, data, kind: self.event_queue.put((kind, ip, data)),
                on_error=lambda err: self.event_queue.put(("error", "", err)),
            )
            self.receiver.start()
        except Exception as exc:
            self.receiver = None
            self._log(f"ERROR starting server: {exc}")
            return

        self.status_lbl.configure(text="● LISTENING", fg="#4ade80")
        self.backend_lbl.configure(
            text=f"Backend: {self.receiver.midi.backend_name}  →  {self.receiver.midi.port_label}",
            fg="#4ade80",
        )
        self.toggle_btn.configure(text="Stop", bg="#dc2626")
        self.port_entry.configure(state=tk.DISABLED)
        self.port_combo.configure(state=tk.DISABLED)
        self._log(f"Listening on UDP 0.0.0.0:{port} -> {self.receiver.midi.port_label}")

    def _stop_server(self) -> None:
        if self.receiver:
            self.receiver.stop()
            self.receiver = None
        self.status_lbl.configure(text="● STOPPED", fg="#f87171")
        self.backend_lbl.configure(text="Backend: Stopped", fg="#94a3b8")
        self.toggle_btn.configure(text="Start", bg="#16a34a")
        self.port_entry.configure(state=tk.NORMAL)
        self.port_combo.configure(state="readonly")
        self._log("Server stopped.")

    def _poll_events(self) -> None:
        log_lines: list[str] = []
        ts = time.strftime("%H:%M:%S")
        try:
            for _ in range(250):
                kind, ip, payload = self.event_queue.get_nowait()
                if kind == "midi":
                    self.packet_count += 1
                    self.pps_window += 1
                    self.last_peer = ip
                    self._flash_led()
                    self._sync_piano_visual(payload)
                    log_lines.append(f"[{ts}] {ip} -> {format_midi(payload)}\n")
                elif kind == "discovery":
                    self.last_peer = ip
                    log_lines.append(f"[{ts}] Discovery ping from {ip} (replied)\n")
                elif kind == "error":
                    log_lines.append(f"[{ts}] Socket error: {payload}\n")
        except queue.Empty:
            pass

        if log_lines:
            self.log_box.configure(state=tk.NORMAL)
            self.log_box.insert(tk.END, "".join(log_lines[-80:]))
            if int(self.log_box.index("end-1c").split(".")[0]) > 400:
                self.log_box.delete("1.0", "150.0")
            self.log_box.see(tk.END)
            self.log_box.configure(state=tk.DISABLED)

        now = time.monotonic()
        if now - self.last_pps_time >= 1.0:
            pps = self.pps_window
            self.pps_window = 0
            self.last_pps_time = now
            self.peer_lbl.configure(
                text=f"Phone: {self.last_peer}  |  {self.packet_count} pkts ({pps}/s)"
            )
        self.root.after(20, self._poll_events)

    def _sync_piano_visual(self, data: bytes) -> None:
        if not data or len(data) < 3:
            return
        msg_type = data[0] & 0xF0
        if msg_type == 0x90:
            self.piano.highlight_note(data[1], data[2] > 0)
        elif msg_type == 0x80:
            self.piano.highlight_note(data[1], False)

    def _open_donate_dialog(self) -> None:
        win = tk.Toplevel(self.root)
        win.title("Support MidiLAN")
        win.geometry("500x360")
        win.configure(bg="#0f172a")
        win.transient(self.root)

        frame = tk.Frame(win, bg="#0f172a", padx=16, pady=14)
        frame.pack(fill=tk.BOTH, expand=True)

        tk.Label(
            frame, text="Support MidiLAN Development", bg="#0f172a", fg="#f8fafc",
            font=("Sans", 13, "bold")
        ).pack(anchor="w")
        tk.Label(
            frame, text="MidiLAN is 100% free & open-source. Voluntary donations help keep it maintained!",
            bg="#0f172a", fg="#94a3b8", font=("Sans", 9), wraplength=460, justify="left"
        ).pack(anchor="w", pady=(4, 12))

        btn_row = tk.Frame(frame, bg="#0f172a")
        btn_row.pack(fill=tk.X, pady=(0, 12))

        StudioButton(
            btn_row, text="☕ Buy Me a Coffee", command=lambda: webbrowser.open(BUY_ME_A_COFFEE_URL),
            bg="#f59e0b", fg="#09090b", padx=12, pady=6, font=("Sans", 9, "bold")
        ).pack(side=tk.LEFT, padx=(0, 8))

        StudioButton(
            btn_row, text="♥ GitHub Sponsors", command=lambda: webbrowser.open(GITHUB_SPONSORS_URL),
            bg="#db2777", fg="#ffffff", padx=12, pady=6, font=("Sans", 9, "bold")
        ).pack(side=tk.LEFT, padx=(0, 8))

        StudioButton(
            btn_row, text="GitHub Repo", command=lambda: webbrowser.open(GITHUB_REPO_URL),
            bg="#334155", fg="#f8fafc", padx=12, pady=6, font=("Sans", 9)
        ).pack(side=tk.LEFT)

        tk.Label(
            frame, text="Crypto Donations (click Copy):", bg="#0f172a", fg="#cbd5e1",
            font=("Sans", 9, "bold")
        ).pack(anchor="w", pady=(4, 6))

        status_var = tk.StringVar(value="")
        for coin, addr in CRYPTO_WALLETS:
            row = tk.Frame(frame, bg="#1e293b", padx=8, pady=5)
            row.pack(fill=tk.X, pady=3)
            tk.Label(row, text=coin, bg="#1e293b", fg="#38bdf8", font=("Sans", 8, "bold"), width=24, anchor="w").pack(side=tk.LEFT)
            tk.Label(row, text=addr[:22] + ("…" if len(addr) > 22 else ""), bg="#1e293b", fg="#e2e8f0", font=("Monospace", 8)).pack(side=tk.LEFT, expand=True, anchor="w")

            def _copy(a=addr, c=coin):
                win.clipboard_clear()
                win.clipboard_append(a)
                status_var.set(f"Copied {c} address to clipboard!")

            StudioButton(
                row, text="Copy", command=_copy, bg="#334155", fg="#f8fafc",
                padx=8, pady=2, font=("Sans", 8)
            ).pack(side=tk.RIGHT)

        tk.Label(frame, textvariable=status_var, bg="#0f172a", fg="#4ade80", font=("Sans", 9)).pack(anchor="w", pady=(8, 0))

    def _on_close(self) -> None:
        self._stop_server()
        self.root.destroy()


def main() -> None:
    parser = argparse.ArgumentParser(description="MidiLAN Cross-Platform DAW Receiver")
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
        print(f"MidiLAN headless listening on UDP {args.port}, {srv.midi.backend_name}: {srv.midi.port_label}")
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
