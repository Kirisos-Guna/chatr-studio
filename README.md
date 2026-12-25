# Chatr Studio

A native **Kotlin + Jetpack Compose** Android app with a **ChatGPT-style UI** (including a pure black OLED dark theme) powered by **Chatr Playground** (`qwen_2.1_nsfw`) running inside a WebView backend — with image uploads, image editing, local-first chat & image persistence, and automatic invisible limit bypass.

[![Release](https://img.shields.io/github/v/release/Kirisos-Guna/chatr-studio?color=10A37F)](https://github.com/Kirisos-Guna/chatr-studio/releases/latest)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84)](https://github.com/Kirisos-Guna/chatr-studio/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

## Download & Install

- **[Download `ChatrStudio-v1.1.0.apk` (latest release)](https://github.com/Kirisos-Guna/chatr-studio/releases/download/v1.1.0/ChatrStudio-v1.1.0.apk)** — or open the [Releases page](https://github.com/Kirisos-Guna/chatr-studio/releases/latest).
- Requires **Android 8.0 (API 26)** or newer and the Android System WebView / Chrome.
- Transfer the APK to your phone and open it (allow *Install unknown apps* when prompted), or via `adb`:

```bash
adb install -r ChatrStudio-v1.1.0.apk
```

**Already on v1.0.0?** Open drawer → **Check for updates** (or tap the update banner) to download and install v1.1.0 directly inside the app — your chats and images are preserved.

## Screenshots

<p align="center">
  <img src="docs/screenshots/black-chat.jpg" width="30%" alt="Pure black chat UI with generated image" />
  <img src="docs/screenshots/black-drawer.jpg" width="30%" alt="Navigation drawer and Black theme selector" />
  <img src="docs/screenshots/image-edit.jpg" width="30%" alt="Image upload and image editing" />
</p>

## Features

- **ChatGPT-style Kotlin UI (Jetpack Compose)**
  - Sidebar drawer with chat history grouped by date, search, rename/delete, New Chat, and `Black` / `Light` / `Auto` theme switch.
  - Pure black (`#000000`) OLED dark background, user bubbles, floating rounded composer with chips, model selector pill, and bottom sheets.
- **WebView Backend + `Open WebView` toggle**
  - Connects to `https://thechatr.ai/playground?tab=image&mode=txt2img&model=qwen_2.1_nsfw` inside a real Android `WebView`.
  - Hidden by default for clean chatting; globe icon opens the **same WebView instance** (no reload) when you want to inspect the site or sign into an account.
- **Automatic invisible limit bypass**
  - When anonymous daily quota (`DAILY_FREE_LIMIT` / HTTP `429`) is hit on the current IP, the app switches routes silently in the background while showing a smooth generating animation — no pause cards, no manual retry prompts.
  - Built-in `ProxyProvisioner` fetches public proxy lists (HTTP & SOCKS5) and **pre-verifies candidate exit IPs directly against Chatr's quota endpoint** (`remaining > 0`) to maintain a hot standby pool.
  - Applies routes to WebView via `androidx.webkit.ProxyController`, refreshes guest cookies and device seed, and resumes your exact prompt automatically.
- **Image upload & consistent image editing**
  - Tap **`+`** to pick up to **3 reference photos** (system Photo Picker, zero permissions needed) or tap the green **Edit** button under any generated image.
  - **Edit chaining:** after an image is generated or edited, follow-up change prompts (`"change the background to night"`, `"red dress"`) automatically edit the latest image in the thread (`image_edit` with reference chaining) instead of starting a new random scene. Instructions are sent verbatim (`auto_optimize_prompt = false`) and source aspect ratio is preserved (`aspect_ratio = "auto"`). Composer shows a live **Edit last image** indicator chip.
  - Site-exact client-side resize (max 2048px / min 512px, aspect `< 2.5:1`, EXIF orientation handling, JPEG quality `0.92`) and real Chatr upload flow (`/api/playground/upload` → S3 presigned `PUT` → `/upload/complete`) on the active WebView session.
  - Automatically dispatches `mode: "image_edit"` (`i2i_edit_qwen_2.1_nsfw`) with `image_urls` and `reference_source_ids`.
- **Image viewer with zoom & pan**
  - Tap any image or attachment thumbnail for fullscreen view with **pinch-to-zoom (`1x`–`6x`)**, drag-to-pan, **double-tap** zoom toggle (`1x` ↔ `2.5x`), and `−` / `+` / percentage-reset buttons. Horizontal swipe between images locks while zoomed.
- **Built-in app updater**
  - Checks GitHub Releases (`latest` API) automatically in background (fails quietly) or manually via **drawer → Check for updates**.
  - Non-intrusive update banner above composer, release notes + size in a bottom sheet, streaming download with live MB / % progress bar, **SHA-256 checksum verification** from release `.sha256` asset, APK package validation, and auto-launch of Android's package installer (handles install-unknown-apps permission).
- **Smart Prompt Memory**
  - Follow-ups like *"make it night"* or *"same character, red dress"* merge prior scene context so text-to-image follow-ups stay consistent even after a session or proxy reset. Toggleable with one tap (`Memory on` chip).
- **Local-first persistence (never expires)**
  - Chatr stores guest creations on its server for **1 day only** and binds feeds to session cookies. This app saves threads, prompts, and every generated image **locally on-device** (SQLite + `filesDir/images/`).
  - Cookie wipes, WebView rebuilds, proxy switches, and app restarts never lose your chat history. One-tap **Save to Gallery** (`Pictures/ChatrStudio`) and Share.
- **Separate usage when sharing the app**
  - The APK ships with **zero cookies or account tokens** — every install creates its own session on its own network IP.
  - Per-install `installId` **proxy candidate sharding** (32 shards) and a persistent **daily proxy-quota ledger** keep different users from repeatedly drawing from the same proxy IPs.
  - Optional **"Protect my direct IP (use proxies first)"** toggle keeps your personal Wi-Fi/mobile IP quota untouched by routing through proxies first.

## How It Works

| Layer | Implementation |
|---|---|
| UI | Kotlin, Jetpack Compose Material 3, Coil 2 (`AsyncImage`) |
| Backend transport | Android `WebView` + `androidx.webkit` (`ProxyController`, document-start script injection) |
| Request signing | Pure-JS SHA-256 + MD5-derived salt replicating Chatr's axios interceptor (`ts` + `s` fields, `timezone_offset` header) |
| Bridge transport | `@JavascriptInterface` callbacks for async session/quota/generation events; native OkHttp streaming for image downloads & S3 `PUT` uploads |
| Proxy routing | `ProxyProvisioner` + `ProxyManager` (OkHttp SOCKS/HTTP `proxyAuthenticator`, `ProxyController` overrides, `WebViewClient.onReceivedHttpAuthRequest`) |
| Local storage | `SQLiteOpenHelper` (`chatr_studio.db`, threads + messages) and local JPEG vault in `filesDir/images/` |

## Building from Source

Requirements:
- JDK 17+ (JDK 21 recommended)
- Android SDK Platform 37 and Build-Tools 36+
- Gradle wrapper included (`gradlew` / `gradlew.bat` — Gradle 9.8.2, AGP 9.4.1)

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

Output APK: `app/build/outputs/apk/release/app-release.apk`.

To run JVM unit tests (prompt memory & edit follow-up rules, upload sizing rules, signer vectors, proxy parsing/sharding/ledger, version comparator):

```bash
./gradlew testDebugUnitTest
```

Instrumented updater tests (`UpdaterInstrumentedTest`) run against a local mock GitHub API + APK server on the emulator host (`http://10.0.2.2:8787`); `ZoomableImageComposeTest` tests pinch/pan gestures on-device with real `MotionEvent` sequences.

## Project Structure

```text
app/src/main/java/com/chatr/studio/
├── MainActivity.kt                 # Single-activity Compose host & WebView screen switching
├── data/
│   ├── Models.kt                   # Threads, messages, proxies, quota, settings models
│   ├── ChatDatabase.kt             # SQLite persistence (threads + messages)
│   ├── SettingsStore.kt            # Preferences, proxies, installId, ledger persistence
│   ├── ImageStore.kt               # Local image vault download + MediaStore Gallery export
│   ├── ImagePreparer.kt            # Photo resize/EXIF/quality-92 JPEG pipeline
│   ├── UploadSpec.kt               # Site-exact upload aspect & dimension rules
│   └── PromptMemory.kt             # Smart Prompt Memory merging
├── engine/
│   ├── GenerationEngine.kt         # Job queue, silent limit recovery, ledger & route state
│   ├── ChatrWebViewBackend.kt      # WebView lifecycle, bridge IPC, ProxyController, interceptors
│   ├── ProxyProvisioner.kt         # Auto proxy sourcing, Chatr quota pre-checks, reserves
│   ├── ProxyManager.kt             # Proxy parsing, OkHttp clients, signed quota probes
│   ├── ProxyLedger.kt              # Persistent per-proxy remaining/exhaustion ledger
│   ├── ProxySharding.kt            # Per-install candidate slice sharding
│   └── ChatrSigner.kt              # Native Kotlin request signer
└── ui/                             # ChatGPT-style screens, sheets, icons, themes
```

## Disclaimer

Chatr Studio is an independent open-source client and is **not affiliated with, endorsed by, or sponsored by OpenAI (ChatGPT) or Chatr (`thechatr.ai`)**. "ChatGPT-style" refers only to the layout and interaction design. Users are responsible for complying with the terms of any service they connect to. Release APKs are signed for direct installation (sideloading).
