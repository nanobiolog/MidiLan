<p align="center">
  <img src="assets/midilan-icon.svg" width="128" height="128" alt="MidiLAN Icon" />
</p>

<h1 align="center">MidiLAN</h1>

<p align="center">
  <strong>Stream a USB-OTG MIDI Piano (or Multi-Touch Digital Piano) from Android over Wi-Fi to Linux, macOS, and Windows DAWs.</strong>
</p>

<p align="center">
  <a href="https://github.com/nanobiolog/midilan/releases"><img src="https://img.shields.io/github/v/release/nanobiolog/midilan?color=38bdf8&style=for-the-badge" alt="Release"></a>
  <a href="https://github.com/nanobiolog/midilan/actions"><img src="https://img.shields.io/github/actions/workflow/status/nanobiolog/midilan/build.yml?style=for-the-badge" alt="Build"></a>
  <a href="https://buymeacoffee.com/nanobiolog"><img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee-ffdd00?style=for-the-badge&logo=buy-me-a-coffee&logoColor=black" alt="Buy Me a Coffee"></a>
</p>

---

## Architecture

```
[USB MIDI Piano] ──(USB OTG)──▶ [Android: MidiLAN App] ──(Wi-Fi UDP :5050)──▶ [Desktop: MidiLAN Receiver] ──▶ [DAW]
                                 └─ Built-in Multi-Touch Piano                 ├─ Linux: Native ALSA ("MidiLAN Out")
                                 └─ Transpose / Sustain / Panic                ├─ macOS: CoreMIDI Virtual Port
                                 └─ LAN Auto-Discovery                         └─ Windows: WinMM / loopMIDI Port
```

---

## Key Features
- **Zero-Config LAN Auto-Discovery**: Tap **Auto-Discover** on Android and it finds your PC automatically.
- **Built-in Digital Piano Keyboard** on **both Android (multi-touch)** and **Desktop (mouse + QWERTY `A–K / W–P`)** with octave shifting, velocity control, and sustain pedal toggle.
- **Studio MIDI Tools**: Real-time **Transpose** (`-24` to `+24`), **Channel Remapper**, **Velocity Scaling**, **Panic (All Notes Off)**, live **MIDI Activity LED**, and **Packets/sec** telemetry.
- **Cross-Platform Desktop Builds**:
  - **Ubuntu / Linux**: Zero external Python dependencies (native `libasound.so.2` ALSA Sequencer virtual port).
  - **macOS**: Native CoreMIDI virtual port (`MidiLAN Out`) via `python-rtmidi`.
  - **Windows**: WinMM output port selector (works seamlessly with [loopMIDI](https://www.tobias-erichsen.de/software/loopmidi.html)).
- **Play Store Ready Android App**: Material 3 dark UI, adaptive vector icon, R8 minification, signed `.aab` + `.apk` CI pipeline.

---

## Quick Start Guide

### 1. Desktop Receiver (Linux, macOS, Windows)

Download the pre-built binary from **[GitHub Releases](https://github.com/nanobiolog/midilan/releases)**, **or** run from source:

#### Ubuntu / Linux
```bash
# Run directly (no pip install needed!)
python3 desktop/midilan_server.py

# Or install app icon, application menu launcher, and Desktop shortcut:
bash desktop/install.sh
```
> If UFW firewall is enabled: `sudo ufw allow 5050/udp`

#### macOS (Intel & Apple Silicon)
```bash
# Run from source (installs python-rtmidi + creates Desktop launcher):
bash desktop/install.sh
```
Or download from Releases:
- **Intel MacBook (`x86_64`)**: `MidiLAN-macOS-Intel.zip`
- **Apple Silicon (`M1/M2/M3/M4`)**: `MidiLAN-macOS-AppleSilicon.zip`

> **First launch on macOS:** If Gatekeeper says the app is from an unidentified developer, run `xattr -cr MidiLAN.app` (or Right-click → **Open**). A virtual CoreMIDI port named **`MidiLAN Out`** appears automatically in Logic Pro, Ableton Live, GarageBand, Reaper, and Bitwig.

#### Windows
1. Install [loopMIDI](https://www.tobias-erichsen.de/software/loopmidi.html) and create a virtual port (e.g. `MidiLAN`).
2. Run `MidiLAN-Windows.exe` from Releases (or run `powershell -ExecutionPolicy Bypass -File desktop\install.ps1`).
3. Select your `loopMIDI` port in the **MIDI Out** dropdown inside MidiLAN.
4. Allow UDP port `5050` in Windows Defender Firewall when prompted.

---

### 2. Android App (Phone / Tablet)

1. Download `app-release.apk` from **[GitHub Releases](https://github.com/nanobiolog/midilan/releases)** and install it on your Android device (Android 6.0+).
2. Connect your USB-only MIDI piano to your phone using a **USB OTG** cable/adapter.
3. Ensure your phone and PC are on the **same Wi-Fi network**.
4. Open **MidiLAN**, tap **Auto-Discover** (or enter your PC's LAN IP shown in the desktop app), and tap **Start Streaming**.
5. Play your piano — or test right away using the built-in **Multi-Touch Digital Piano**!

---

### 3. DAW Setup
Select **`MidiLAN Out`** (or your `loopMIDI` port on Windows) as the MIDI input device in:
- **Ardour / Reaper / Bitwig / LMMS / Qtractor** (Linux)
- **Logic Pro / Ableton Live / GarageBand / Reaper** (macOS)
- **FL Studio / Ableton Live / Reaper / Cubase** (Windows)

---

## Play Store & Privacy
- **Privacy Policy**: [PRIVACY_POLICY.md](PRIVACY_POLICY.md)
- **Play Store Release Guide**: [PLAY_STORE_GUIDE.md](PLAY_STORE_GUIDE.md)

---

## Support & Donations

MidiLAN is 100% free and open-source. If it saves you from buying a wireless MIDI adapter, consider supporting the project:

- ☕ **Buy Me a Coffee**: https://buymeacoffee.com/nanobiolog
- ♥ **GitHub Sponsors**: https://github.com/sponsors/nanobiolog
- **Polygon / EVM (POL, USDC, USDT)**: `0xfb9558be3e9b957679d6f3133e4509378b7cdd65` (low fees; also 1-click copyable inside the Desktop app)
