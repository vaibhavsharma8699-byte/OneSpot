# OneSpot — One UI Spotlight Search for Android

![Min SDK](https://img.shields.io/badge/Min%20SDK-Android%2012%20(API%2031)-24C8FF)
![Target SDK](https://img.shields.io/badge/Target%20SDK-Android%2015%20(API%2035)-A033FF)
![License: MIT](https://img.shields.io/badge/License-MIT-28D57C)

**OneSpot** is a fast, lightweight, open-source Spotlight search overlay built natively in Kotlin and Android Views for Samsung One UI (and Android 12+ devices). It pairs frosted Midnight Navy & Cyan-Violet aesthetics with fluid spring animations, lockscreen-aware controls, on-device file & photo indexing, app shortcuts, and optional **Shizuku** integration.

---

## Features

- **Clean One UI App Grid:** Renders native app icons cleanly in a 4×2 (or 5×2) grid without extra icon borders or cluttered text labels.
- **Long-Press App Shortcuts:** Press and hold any app to open curated deep-link shortcuts (YouTube, Instagram, WhatsApp, Netflix, Blinkit, Zepto, Zomato, Swiggy, Myntra, Flipkart, Amazon, and Google apps) plus static shortcuts parsed from installed APKs (`@xml/shortcuts`), **App Info**, and **Force Stop**.
- **Long-Press Contact Actions:**
  - **Tap:** Places a call immediately via `TelecomManager.placeCall` / Shizuku (supports lockscreen calling).
  - **Long-press:** Opens a quick action sheet for **Call on WhatsApp**, **Message on WhatsApp**, or **Text via Google Messages**.
- **On-Device File & Photo Indexing:** Searches up to 5,000 recent local files, PDFs, downloads, videos, and photos via `MediaStore` with cached image thumbnails.
- **Content-Aware Search Prompts:**
  - Searching an uninstalled app prompts **Install on Play Store** (with real Play Store icon), alongside smartly ranked **YouTube** (channel/video queries) and **Google Maps** (addresses/places) prompts.
  - Searching a phone number offers both **Direct Call** and **Save to Contacts**.
- **Built-in QR Scanner & Voice Search:**
  - Compact **Voice Typing** and **QR Scanner** (`CameraX` + offline `ZXing`) buttons directly on the search bar.
  - Scanning a **UPI Payment QR** automatically prompts unlock and opens **Samsung Wallet** (or **Google Pay** / UPI app fallback) with the UPI ID pre-filled, ready to enter the amount.
  - Scanning a **Wi-Fi QR** saves/connects via Android's Wi-Fi suggestion dialog; URL QRs open inside the sandboxed browser.
- **Lockscreen-Safe Web Browsing (`Summary` + Sandboxed `WebView`):**
  - Displays an instant summary + up to 3 thumbnail images, plus a **Browse** tab with a cookie-isolated, file-access-disabled `WebView` so you can click links and view images safely on the lockscreen before unlocking to open externally.
- **Stateful One UI Quick Toggles:** Single-tile live switches (*Dark Mode*, *120Hz Smooth*, *Extra Dim*, *Eye Comfort*, *Power Saving*, *Wi-Fi*, *Bluetooth*, *Auto-Rotate*, *Do Not Disturb*) that reflect live system state and light up when enabled.
- **Lockscreen Safe Mode & PIN Prompt:**
  - Dedicated **App Drawer Settings Hub** (`SettingsActivity`) to configure every lockscreen permission and appearance preference.
  - Launching apps, shortcuts, files, or web actions from the lockscreen automatically invokes `KeyguardManager.requestDismissKeyguard` so your PIN/biometric prompt appears cleanly.
- **One-Time Persistent Permissions via Shizuku:**
  - When Shizuku binds once, OneSpot grants `CALL_PHONE`, `WRITE_SECURE_SETTINGS`, and `WRITE_SETTINGS` persistently so lockscreen calling (`TelecomManager`) and display/battery/rotation toggles continue working even after Shizuku is stopped.

---

## Architecture & File Overview

```text
app/src/main/java/com/onespot/launcher/
├── SettingsActivity.kt         # App-drawer hub for triggers, lockscreen & appearance
├── SpotlightActivity.kt        # Translucent blurred search overlay & fluid animations
├── SpotlightShortcutActivity.kt# CREATE_SHORTCUT target for launchers & Good Lock
├── OneSpotTileService.kt       # Quick Settings tile (works from lockscreen & shade)
├── SearchEngine.kt             # In-memory fuzzy search, unit converter & math parser
├── ResultAdapter.kt            # Multi-type GridLayoutManager adapter
├── FileIndexer.kt              # MediaStore file/photo indexer & thumbnail LRU cache
├── AppShortcutManager.kt       # Curated deep-links + installed APK shortcut XML parser
├── ContactActionHelper.kt      # WhatsApp VoIP/chat & Google Messages intent launcher
├── WebSearchClient.kt          # Lightweight HTTPS summary & thumbnail fetcher
├── QrActionHelper.kt           # Offline ZXing QR decoder + UPI (Samsung Wallet/GPay) & Wi-Fi parser
├── ShizukuBridge.kt            # Shizuku UserService binder & persistent grants
├── ShizukuShellService.kt      # AIDL shell service (UID 2000)
└── OneSpotPrefs.kt             # SharedPreferences wrapper
```

---

## Privacy & Permission Transparency

OneSpot contains **zero analytics, zero ads, zero tracking SDKs, and zero background data collection**. Every permission in [`AndroidManifest.xml`](app/src/main/AndroidManifest.xml) maps directly to a user-facing feature:

| Permission | Purpose |
| :--- | :--- |
| `READ_CONTACTS` | Search contacts and look up WhatsApp VoIP entries for long-press contact actions. |
| `CALL_PHONE` | Place calls directly (including via `TelecomManager` on lockscreen when enabled). |
| `QUERY_ALL_PACKAGES` | List installed launcher apps and parse their static app shortcuts. |
| `MANAGE_EXTERNAL_STORAGE` / `READ_MEDIA_*` | Optional; indexes local documents, downloads, photos, and videos on-device. |
| `INTERNET` | Only invoked when you tap **Web Results** or browse inside the sandboxed web card. |
| `CAMERA` | Only activated when you tap the QR Scanner icon on the search bar (100% on-device decoding). |
| `WRITE_SECURE_SETTINGS` / `WRITE_SETTINGS` | Optional; granted via Shizuku so display/power/rotation toggles work without Shizuku running. |

---

## Setup & Usage

1. **Install the APK** from [Releases](../../releases) (or build from source below).
2. Open **OneSpot** from your App Drawer to launch the **Settings & Lockscreen Hub**:
   - Grant **Contacts & Call**, **Files** (for document/photo search), and **Shizuku** (optional, for shell toggles and one-time persistent grants).
   - Set **Battery → Unrestricted** for smooth background readiness.
3. **Bind a Trigger:**
   - **Good Lock → One Hand Operation+:** Map a gesture to *Shortcuts → OneSpot Search* (and enable *Use on lock screen*).
   - **Quick Settings Tile:** Add the **OneSpot** tile to your Quick Settings panel.
   - **Digital Assistant / Side Button Mode:** Configure `ASSIST` or enable *Side Button / Corner Mode* inside Settings.

---

## Building from Source

Requires **JDK 17** and **Android SDK API 35**:

```bash
./gradlew assembleDebug
```

The signed debug APK is generated at:
`app/build/outputs/apk/debug/app-debug.apk`

---

## License

Released under the [MIT License](LICENSE).
