#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$HOME/.local/share/midilan"
DESKTOP_DIR="$HOME/.local/share/applications"

mkdir -p "$APP_DIR" "$DESKTOP_DIR"
cp "$SCRIPT_DIR/alsa_midi.py" "$SCRIPT_DIR/midilan_server.py" "$APP_DIR/"
chmod +x "$APP_DIR/midilan_server.py"

cat > "$DESKTOP_DIR/midilan.desktop" <<EOF
[Desktop Entry]
Name=MidiLAN Receiver
Comment=Receive USB-OTG MIDI over Wi-Fi from Android into ALSA DAW
Exec=python3 $APP_DIR/midilan_server.py
Terminal=false
Type=Application
Categories=AudioVideo;Audio;Midi;
EOF

echo "Installed MidiLAN Receiver to $APP_DIR"
echo "Desktop entry created at $DESKTOP_DIR/midilan.desktop"
echo "Run directly with: python3 $APP_DIR/midilan_server.py"
