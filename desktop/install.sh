#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
OS="$(uname -s)"

if [[ "$OS" == "Linux" ]]; then
  APP_DIR="$HOME/.local/share/midilan"
  DESKTOP_DIR="$HOME/.local/share/applications"
  ICON_DIR="$HOME/.local/share/icons/hicolor/scalable/apps"

  mkdir -p "$APP_DIR/assets" "$DESKTOP_DIR" "$ICON_DIR"
  cp "$SCRIPT_DIR/alsa_midi.py" "$SCRIPT_DIR/midi_backend.py" "$SCRIPT_DIR/donations.py" "$SCRIPT_DIR/midilan_server.py" "$APP_DIR/"
  if [[ -f "$ROOT_DIR/assets/midilan-icon.svg" ]]; then
    cp "$ROOT_DIR/assets/midilan-icon.svg" "$ICON_DIR/midilan.svg"
    cp "$ROOT_DIR/assets/midilan-icon.svg" "$APP_DIR/assets/"
  fi
  if [[ -f "$ROOT_DIR/assets/midilan-icon.png" ]]; then
    cp "$ROOT_DIR/assets/midilan-icon.png" "$APP_DIR/assets/"
  fi
  chmod +x "$APP_DIR/midilan_server.py"

  cat > "$DESKTOP_DIR/midilan.desktop" <<EOF
[Desktop Entry]
Name=MidiLAN Receiver
Comment=Receive USB-OTG MIDI over Wi-Fi from Android into DAW
Exec=python3 $APP_DIR/midilan_server.py
Icon=midilan
Terminal=false
Type=Application
Categories=AudioVideo;Audio;Midi;
EOF

  if [[ -d "$HOME/Desktop" ]]; then
    cp "$DESKTOP_DIR/midilan.desktop" "$HOME/Desktop/midilan.desktop"
    chmod +x "$HOME/Desktop/midilan.desktop"
    gio set "$HOME/Desktop/midilan.desktop" metadata::trusted true 2>/dev/null || true
  fi

  echo "Installed MidiLAN Receiver (Linux) to $APP_DIR"
  echo "Launcher created at $DESKTOP_DIR/midilan.desktop"

elif [[ "$OS" == "Darwin" ]]; then
  APP_DIR="$HOME/Library/Application Support/MidiLAN"
  mkdir -p "$APP_DIR/assets"
  cp "$SCRIPT_DIR/alsa_midi.py" "$SCRIPT_DIR/midi_backend.py" "$SCRIPT_DIR/donations.py" "$SCRIPT_DIR/midilan_server.py" "$APP_DIR/"
  cp "$ROOT_DIR/assets/midilan-icon.png" "$APP_DIR/assets/" 2>/dev/null || true
  python3 -m pip install --user -r "$SCRIPT_DIR/requirements.txt"

  cat > "$HOME/Desktop/MidiLAN.command" <<EOF
#!/usr/bin/env bash
python3 "$APP_DIR/midilan_server.py"
EOF
  chmod +x "$HOME/Desktop/MidiLAN.command"
  echo "Installed MidiLAN Receiver (macOS). Double-click MidiLAN.command on your Desktop."
else
  echo "Unsupported OS: $OS. On Windows, run desktop/install.ps1."
  exit 1
fi
