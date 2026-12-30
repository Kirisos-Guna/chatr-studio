# Chatr Studio

A native **Kotlin + Jetpack Compose** Android app with a **ChatGPT-style UI** (including a pure black OLED dark theme) powered by two hidden-WebView backends — **Chatr Playground** (`qwen_2.1_nsfw`, image generation) and **Duck.ai** (`https://duck.ai/`, private text chat) — with image uploads, image editing, local-first chat & image persistence, and automatic invisible limit bypass on both backends.

[![Release](https://img.shields.io/github/v/release/Kirisos-Guna/chatr-studio?color=10A37F)](https://github.com/Kirisos-Guna/chatr-studio/releases/latest)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84)](https://github.com/Kirisos-Guna/chatr-studio/releases/latest)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

## Download & Install

- **[Download `ChatrStudio-v1.2.0.apk` (latest release)](https://github.com/Kirisos-Guna/chatr-studio/releases/download/v1.2.0/ChatrStudio-v1.2.0.apk)** — or open the [Releases page](https://github.com/Kirisos-Guna/chatr-studio/releases/latest).
- SHA-256: see [`ChatrStudio-v1.2.0.apk.sha256`](https://github.com/Kirisos-Guna/chatr-studio/releases/download/v1.2.0/ChatrStudio-v1.2.0.apk.sha256) (the in-app updater verifies it automatically). Build output: `app/build/outputs/apk/release/app-release.apk`.
- Requires **Android 8.0 (API 26)** or newer and the Android System WebView / Chrome.
- Transfer the APK to your phone and open it (allow *Install unknown apps* when prompted), or via `adb`:

```bash
adb install -r ChatrStudio-v1.2.0.apk
```

**Already on v1.1.0?** Open drawer → **Check for updates** (or tap the update banner) to download and install v1.2.0 directly inside the app — your chats and images are preserved.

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
- **Duck.ai hidden-WebView chat backend (`https://duck.ai/`)**
  - Second provider in the model picker: **GPT-6 Luna**, **GPT-5.4 mini**, **Claude Haiku 5.5**, **Mistral Small 4**, **gpt-oss 120B**, **Gemma 4 31B** (the anonymous Free tier from Duck.ai's live model catalog).
  - A dedicated hidden `WebView` loads the real `https://duck.ai/` page; `duck_bridge.js` is injected at document start and speaks the site's own `/duckchat/v1/*` protocol: `GET /duckchat/v1/status` → `x-vqd-hash-1` JSA challenge solved exactly like the site (sandboxed same-origin iframe, SHA-256 of `client_hashes`, base64 proof) → `POST /duckchat/v1/chat` SSE stream (incremental `message` deltas rendered live in the chat bubble) with the next challenge taken from every response header.
  - Chat is stateless on the wire: each turn sends the thread's real history (`user` content parts + `assistant` `parts` schema, the same shape the live site sends).
  - **Attachments (`+` button / Add files chip):** PDF documents (SAF picker, Free-tier limits enforced: ≤5 MB per file, ≤3 files, ≤5 MB combined) and images (downscaled to the 512 px Free-tier box, ≤3 per message), sent as the live `file` / `image` content parts. Attachments are kept locally and re-sent through history on follow-up turns (budgeted ≤7.5 MB per request); image attachments render as thumbnails, PDFs as doc chips.
  - **Reasoning mode (`Fast` / `Reasoning` chip):** mirrors the duck.ai Fast/Reasoning picker — Fast sends `reasoningEffort:"none"`, Reasoning sends the model's mapped effort (`low`) from the live catalog (`gpt-6-luna`, `gpt-5.4-mini`, `claude-haiku-5-5`, `gemma4-31b`; `gpt-oss-120b` always `low`; Mistral has no reasoning mode). The `role:"reasoning"` stream is stored per message and shown live while thinking + in a collapsible "Show reasoning" block on the answer.
  - **Tools menu (`Tools` chip):** *Web Search* (`canUseWebSearch:true` + `metadata.canUseWebSearch`) → web-sourced answers; *Create Image* (`metadata.toolChoice:{GenerateImage:true}` + `canDelegateImageGeneration`) → the generated image arrives base64 in the `generate-image` ui-component frame, is saved locally and rendered in the bubble (zoom/save/share); *Customize responses* → flat `metadata.customization` object (Tone: Default/Casual/Professional/Friendly/Playful/Empathetic/Ducky, Length: Default/Short/Shortest, Additional instructions).
  - **Same automatic invisible limit bypass as Chatr:** HTTP `429 ERR_USER_LIMIT` / `ERR_CONVERSATION_LIMIT` / `ERR_ACCOUNT_LIMIT` / `ERR_RATE_LIMIT`, blocked `fixedCostWindowUsage.windows[]`, anti-bot gates (`418 ERR_CHALLENGE` / `ERR_BN_LIMIT`), or a `statusV2` chat-unavailable status all trigger a silent route rotation — pre-verified proxy whose exit IP is checked against Duck.ai's own `/duckchat/v1/status` oracle, fresh WebView session (duck.ai cookies expired only; Chatr's session untouched), and the **same prompt re-dispatched automatically**. The limit never surfaces in the UI.
  - Separate Duck ledger/provisioner so Duck-verified routes never mix with Chatr-verified routes; "Open Live WebView" shows the hidden WebView of the selected provider.
- **Automatic invisible limit bypass (Chatr images)**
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
| Backend transport | Android `WebView` + `androidx.webkit` (`ProxyController`, document-start script injection) — two hidden WebViews (Chatr + Duck.ai) |
| Request signing | Pure-JS SHA-256 + MD5-derived salt replicating Chatr's axios interceptor (`ts` + `s` fields, `timezone_offset` header) |
| Duck.ai protocol | `duck_bridge.js` evaluates the live `x-vqd-hash-1` JSA challenge in a sandboxed same-origin iframe (the site's own routine), SHA-256s `client_hashes` (WebCrypto with a pure-JS fallback for non-secure origins), POSTs `/duckchat/v1/chat` SSE, rotates the challenge from each response header; `DuckProtocol.kt` classifies `statusV2`/`fixedCostWindowUsage`/`ERR_*` payloads |
| Bridge transport | `@JavascriptInterface` callbacks for async session/quota/generation/delta events; native OkHttp streaming for image downloads & S3 `PUT` uploads |
| Proxy routing | `ProxyProvisioner` + `ProxyManager` (OkHttp SOCKS/HTTP `proxyAuthenticator`, `ProxyController` overrides, `WebViewClient.onReceivedHttpAuthRequest`); Duck routes pre-verified against `https://duck.ai/duckchat/v1/status` |
| Local storage | `SQLiteOpenHelper` (`chatr_studio.db` v3, threads + messages incl. streamed Duck replies) and local JPEG vault in `filesDir/images/` |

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

To run JVM unit tests (prompt memory & edit follow-up rules, upload sizing rules, signer vectors, proxy parsing/sharding/ledger, version comparator, Duck.ai protocol/status/error/history parsing):

```bash
./gradlew testDebugUnitTest
```

### Duck.ai limit-recovery test (automated, deterministic)

`DuckLimitRecoveryInstrumentedTest` proves the full hidden-WebView path on an emulator — JSA challenge solve, SSE streaming, `429 ERR_USER_LIMIT` classification, silent route rotation via `ProxyController`, WebView rebuild, and re-dispatch of the same prompt — against a host-side mock harness:

```bash
node test_harness/duck_mock_server.mjs          # host: :8791 direct-limited origin + :8792 fresh HTTP proxy (10.0.2.2)
./gradlew connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.chatr.studio.DuckLimitRecoveryInstrumentedTest
```

The mock verifies the bridge's `X-Vqd-Hash-1` proof (SHA-256 of `client_hashes`, `challenge_id`, origin) exactly like the real service, answers the direct route's first `/chat` with `429 {"type":"ERR_USER_LIMIT"}`, and serves the recovery reply only through the proxy identity — so the test fails unless the app really rotated to a fresh verified route and resumed the prompt. `DuckLiveSmokeInstrumentedTest` is a live smoke test against the real `https://duck.ai/` (needs emulator internet + anonymous quota).

Other instrumented tests: `UpdaterInstrumentedTest` runs against a local mock GitHub API + APK server on the emulator host (`http://10.0.2.2:8787`); `ZoomableImageComposeTest` tests pinch/pan gestures on-device with real `MotionEvent` sequences.

## Project Structure

```text
app/src/main/java/com/chatr/studio/
├── MainActivity.kt                 # Single-activity Compose host & WebView screen switching
├── data/
│   ├── Models.kt                   # Threads, messages, proxies, quota, settings, provider model catalog
│   ├── ChatDatabase.kt             # SQLite persistence (threads + messages, v3 with Duck answers)
│   ├── SettingsStore.kt            # Preferences, proxies, installId, ledger persistence (Chatr + Duck)
│   ├── ImageStore.kt               # Local image vault download + MediaStore Gallery export
│   ├── ImagePreparer.kt            # Photo resize/EXIF/quality-92 JPEG pipeline
│   ├── UploadSpec.kt               # Site-exact upload aspect & dimension rules
│   └── PromptMemory.kt             # Smart Prompt Memory merging
├── engine/
│   ├── GenerationEngine.kt         # Job queue, silent limit recovery (both providers), route state
│   ├── ChatrWebViewBackend.kt      # Chatr WebView lifecycle, bridge IPC, ProxyController, interceptors
│   ├── DuckWebViewBackend.kt       # Duck.ai hidden WebView lifecycle, bridge IPC, duck-only cookie reset
│   ├── DuckProtocol.kt             # Pure-JVM Duck.ai status/error classification, history builder, runtime URL
│   ├── ProxyProvisioner.kt         # Auto proxy sourcing, provider quota pre-checks, reserves
│   ├── ProxyManager.kt             # Proxy parsing, OkHttp clients, Chatr signed + Duck status quota probes
│   ├── ProxyLedger.kt              # Persistent per-proxy remaining/exhaustion ledger
│   ├── ProxySharding.kt            # Per-install candidate slice sharding
│   └── ChatrSigner.kt              # Native Kotlin request signer
├── assets/
│   └── duck_bridge.js              # In-page Duck.ai bridge: JSA challenge solver + SSE chat (injected at document start)
└── ui/                             # ChatGPT-style screens, sheets, icons, themes

test_harness/
└── duck_mock_server.mjs            # Host mock for DuckLimitRecoveryInstrumentedTest (:8791 origin, :8792 fresh proxy)
```

## Disclaimer

Chatr Studio is an independent open-source client and is **not affiliated with, endorsed by, or sponsored by OpenAI (ChatGPT) or Chatr (`thechatr.ai`)**. "ChatGPT-style" refers only to the layout and interaction design. Users are responsible for complying with the terms of any service they connect to. Release APKs are signed for direct installation (sideloading).
