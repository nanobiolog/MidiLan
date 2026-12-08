# Google Play Store Production Release Guide

MidiLAN is pre-configured for Google Play Store production builds (`bundleRelease` `.aab` with R8 code shrinking, resource shrinking, adaptive icons, and `targetSdk = 34`).

## 1. Generate Your Upload Keystore (One-Time)
Run this locally (keep the `.jks` file safe and **never commit it to Git**):

```bash
keytool -genkeypair -v \
  -keystore midilan-upload.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias midilan
```

Encode it to Base64 for GitHub Actions:
```bash
base64 -w 0 midilan-upload.jks > keystore.b64
```

## 2. Add GitHub Repository Secrets
In **GitHub Repo → Settings → Secrets and variables → Actions**, add:
- `KEYSTORE_BASE64`: Contents of `keystore.b64`
- `KEYSTORE_PASSWORD`: Your keystore password
- `KEY_ALIAS`: `midilan`
- `KEY_PASSWORD`: Your key password

When these 4 secrets are set, every tagged release (`v*`) automatically signs both `app-release.aab` (for Google Play) and `app-release.apk` (for direct sideloading).

## 3. Google Play Payments, Buy Me a Coffee & Crypto Compliance
- **Crypto is excluded from the Android app**: Google Play's Payments and Cryptocurrency/Financial Features policies prohibit collecting crypto tips inside Play Store apps without financial declarations/licensing. Crypto wallet addresses are kept **only** in the Desktop app (`desktop/donations.py`) and GitHub README.
- **Buy Me a Coffee (`https://buymeacoffee.com/nanobiolog`)**: Wired to the **☕ Coffee** button in the Android app and framed strictly as voluntary developer support (not a charitable "donation", which Google reserves for verified 501(c)(3) non-profits) with **zero in-app unlocks or perks**.
- **Important Fallback**: If a Google Play automated reviewer ever flags the external Buy Me a Coffee link, the 100%-safe alternative is either removing the external link from the Play Store flavor or adding a Google Play Billing consumable "Tip Jar" product.

## 4. Upload to Google Play Console
1. Create a new app in [Google Play Console](https://play.google.com/console) with package ID `com.midilan.app` (change `applicationId` in `android/app/build.gradle.kts` if you want a different package name).
2. Upload `assets/midilan-icon.png` (512×512) as your **App Icon**.
3. Set your **Privacy Policy URL** to:
   `https://github.com/nanobiolog/midilan/blob/main/PRIVACY_POLICY.md`
4. Complete **Data Safety**: declare *No data collected* and *No data shared with third parties*.
5. Upload `app-release.aab` from the GitHub Release assets to **Internal Testing → Closed Testing → Production**.
