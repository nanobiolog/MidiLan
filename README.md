# MidiLAN

Stream a **USB-only MIDI piano** through an **Android phone (via USB OTG)** over **Wi-Fi LAN (UDP)** to an **Ubuntu PC DAW** (ALSA Sequencer).

```
[MIDI Piano] --(USB + OTG)--> [Android: MidiLAN App] --(Wi-Fi UDP :5050)--> [Ubuntu: MidiLAN Receiver] --> [ALSA "MidiLAN Out"] --> [DAW]
```

## Features
- **Zero-dependency Ubuntu Desktop GUI** (`python3` + `tkinter` + `libasound.so.2` via `ctypes`)
- **Native ALSA Sequencer Port** (`MidiLAN Out`) — appears directly in Ardour, Reaper, Bitwig, LMMS, Qtractor, etc.
- **LAN Auto-Discovery** — tap **Auto-Discover PC** on your phone to find your Ubuntu PC automatically.
- **Low-latency UDP streaming** with WakeLock & Wi-Fi High-Perf Lock.
- **Built-in Test Note (C4)** buttons on both phone and desktop to verify routing before plugging in your piano.

---

## 1. Ubuntu Desktop Receiver

No `pip install` needed — uses Python's built-in `tkinter` and system `libasound.so.2`.

```bash
cd desktop
python3 midilan_server.py
```

Optional: install as a desktop app launcher (`MidiLAN Receiver`):
```bash
./desktop/install.sh
```

Headless mode:
```bash
python3 desktop/midilan_server.py --headless --port 5050
```

> **Firewall note:** If UFW is enabled on Ubuntu, allow UDP port `5050`:
> ```bash
> sudo ufw allow 5050/udp
> ```

---

## 2. Android App (APK)

Download the pre-built APK from the **Releases** page (or **Actions** -> latest workflow run -> `midilan-release-apk` / `midilan-debug-apk`).

1. Install the APK on your Android phone (Android 6.0+).
2. Connect your MIDI piano to the phone using a **USB OTG** adapter.
3. Make sure your phone and Ubuntu PC are on the **same Wi-Fi network**.
4. Open **MidiLAN** on your phone, tap **Auto-Discover PC** (or enter your Ubuntu PC's LAN IP), and tap **Start Streaming**.
5. In your Ubuntu DAW, select **MidiLAN Out** as your MIDI input device.
