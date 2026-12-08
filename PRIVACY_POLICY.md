# Privacy Policy for MidiLAN

**Effective Date:** December 8, 2026

MidiLAN ("the App") is an open-source utility developed by `nanobiolog` that bridges USB-OTG MIDI keyboards and an on-screen digital piano over your local Wi-Fi network (LAN) to a DAW on your desktop computer.

## 1. Data Collection
**MidiLAN does not collect, store, sell, or transmit any personal data.**
- No user accounts or sign-ins.
- No analytics, tracking SDKs, or advertising libraries.
- No cloud servers: all MIDI traffic and LAN discovery packets stay strictly inside your local Wi-Fi network between your Android device and your computer.

## 2. Permissions Used
- **Internet / Network / Wi-Fi State (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`)**: Used solely to discover your desktop receiver on your local network and stream MIDI UDP packets directly to your computer's local IP address.
- **Wake Lock (`WAKE_LOCK`)**: Used only while streaming is active to prevent Wi-Fi latency spikes or audio dropouts when the screen dims.
- **USB Host / MIDI**: Used solely to read MIDI messages from a class-compliant USB MIDI keyboard connected via an OTG adapter.

## 3. Local Preferences
The App stores your last used local PC IP address and UDP port locally on your device using Android `SharedPreferences`. You can clear this at any time by clearing the App's data in Android Settings.

## 4. Third-Party Links
The optional "Support / Donate" dialog contains external links (such as Buy Me a Coffee or GitHub Sponsors). If you choose to visit those links, their respective privacy policies apply.

## 5. Contact
For questions or privacy inquiries, please open an issue at:
https://github.com/nanobiolog/midilan/issues
