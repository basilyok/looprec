# LoopRec — Low-Power Rolling Audio Loop Recorder for Android

LoopRec is a battery-conscious Android audio dashcam that continuously maintains a rolling ring buffer of audio, lets you save the last X (or keep recording an extended clip), optionally transcribes recordings with speaker labeling and AI summaries, and supports two-way backup to Google Drive and/or a local/external sync folder.

## Features

- **Rolling Loop Recording (30s–60m)**: Configure loop length with quick presets or a custom slider while recording. Older encoded audio slabs are evicted automatically from disk.
- **Instant Non-Interruptive Export**: Tap **Save Last …** inside the app or **Save Loop** directly from the notification shade to mux a standard `.m4a` clip without pausing live capture.
- **Save & Keep Recording**: Tap **Save Last … & Keep Recording** (or **Save & Continue** in the notification) to start an extended clip that begins with the buffered last X and keeps growing with live audio until you tap **Finish & Save Clip** (or Discard). The rolling loop keeps running underneath, and Stop also saves an in-progress clip. Exports stream from disk, so even long clips use little memory.
- **Google Recorder-Style Transcription & Speaker Labeling (BYOK)**:
  - Runs automatically post-save via `WorkManager` (zero impact on 24/7 loop battery life).
  - Pluggable providers in **Settings**: **AssemblyAI**, **Deepgram (`nova-3`)**, **OpenAI (`gpt-4o-transcribe-diarize`)**, and **Google Gemini (`gemini-transcribe-1`)**. API keys are encrypted locally using Android Keystore (`AES/GCM/NoPadding`) and are never uploaded to cloud backups.
  - Multilingual auto-detect with optional language lock, automatic AI titles & collapsible bullet summaries (never overwrites manually edited titles).
  - Dedicated **Clip Detail** screen with word-by-word playback highlight (turn-level fallback when unavailable), tap-to-seek, playback speed (`0.75x`–`2x`), speaker filter chips, per-clip speaker renaming, single-turn reassignment, inline typo editing, full-text search across clips/transcripts/speakers, and `.txt`/`.md`/`.srt`/copy export.
- **Cross-Clip Automatic Speaker Recognition**: Optional downloadable ~28 MB 3D-Speaker CAM++ ONNX voice-embedding model runs lazily on-device (`onnxruntime-android`), works across all cloud transcription providers, auto-labels high-confidence returning speakers, and suggests borderline matches. Voiceprints sync across devices via `known_speakers.json`.
- **Two-Way Cloud Backup & Sync (Event-Driven, Zero Periodic Polling)**:
  - Enable **Google Drive** (REST API v3 with the non-sensitive `drive.file` scope) and/or a **Local/SAF Sync Folder** (Syncthing, FolderSync, Nextcloud, SD card) simultaneously.
  - Both targets share the identical visible layout: `LoopRec/known_speakers.json` and `LoopRec/<date_title>__<clipId>/{audio.m4a, transcript.md, clip.looprec.json}`.
  - Cloud-only clips appear inline in **Saved Loops** with auto-synced transcripts for instant cross-device search and on-demand `.m4a` download.
  - Ask-on-delete ("This device only" vs "Delete everywhere") plus per-clip **Remove download** and **Free Up Audio** storage management.
  - Defaults to **Wi-Fi only** for cloud jobs, with optional cellular and charging toggles.
- **Built-In Saved Loops Library**: Play, scrub, search, rename, delete, share via `FileProvider`, or export `.m4a` and transcript files to device storage via Android's Storage Access Framework.
- **Automatic GitHub Self-Updates**: Checks GitHub Releases automatically when opened (zero background polling while closed), verifies downloaded `.apk` packages against GitHub's SHA-256 asset digest, guides one-time *Install unknown apps* permission if needed, and launches Android's native package updater.

## Battery Optimization Architecture

- **500 ms Coalesced Audio Reads**: Uses an oversized 2-second `AudioRecord` ring buffer and blocks in 500 ms chunks (~2 wakeups/sec) when screen is off or level metering is disabled.
- **Hardware AAC-LC Encoding**: Offloads compression directly to `MediaCodec` hardware encoders.
- **Zero Notification & Background Sync Polling**: Native SystemUI chronometer notification (`setUsesChronometer(true)`); UI telemetry suspends completely when backgrounded or screen-off; sync & transcription use strictly one-shot event-driven `WorkManager` jobs with zero `PeriodicWorkRequest` wakeups.
- **Lazy On-Device Voiceprint Engine**: Closes the ONNX Runtime session immediately after each embedding extraction so zero model RAM stays pinned while recording.

## Google Drive OAuth Setup (Optional)

Transcription and **Local/SAF Folder** sync work immediately with zero Google Cloud setup. To enable **Google Drive** sync:

### Option 1 (Recommended — No SHA-1 Needed): Desktop App OAuth
1. Create a free project in [Google Cloud Console](https://console.cloud.google.com/) and enable the **Google Drive API**.
2. Configure the **OAuth consent screen** (External, Testing → add your Google account email) and add the non-sensitive `https://www.googleapis.com/auth/drive.file` scope.
3. Under **Credentials → Create Credentials → OAuth client ID**, choose **Desktop app**.
4. Open **LoopRec → Settings → Cloud Backup & Sync → Setup Guide**, paste the **Client ID** and **Client Secret**, and tap **Save & Sign In via Browser** (uses a local `http://127.0.0.1:<port>` loopback PKCE callback with zero SHA-1 registration required). Credentials are stored encrypted locally via Android Keystore.

### Option 2 (Native Play Services): Android OAuth Client
1. Complete steps 1–2 above, then create an **Android** OAuth 2.0 Client ID using package name `com.basilyok.looprec` and the release signing **SHA-1** fingerprint `45:32:BE:8B:F7:39:E2:00:4E:03:0B:A4:32:9B:EB:CF:D4:09:28:79` (also copyable inside **LoopRec → Settings → Cloud Backup & Sync → Setup Guide**).
2. Changes can take a few minutes to propagate; if Google Play Services still reports `UNREGISTERED_ON_API_CONSOLE`, use Option 1 above.

## Tasker & Automation (Plugin Mode + 1-Tap Shortcut Mode)

All automation actions automatically use LoopRec's **current loop length and quality settings**.

### 1. Plugin Mode (`Action → Plugin → LoopRec`)
Select an action under **Plugin → LoopRec**, then tap the **`Configuration ✏️`** pencil icon once on Tasker's `Action Edit` screen before pressing `←` Back (Tasker requires tapping `✏️` once on all plugins; LoopRec's 7 individual actions auto-complete immediately with **zero form to fill out** and return `%looprec_*` output variables):

- **Start Loop Recording** (`start_recording`, aliases: `start`, `record`, `start_loop_recording`)
- **Save Buffered** (`save_loop`, aliases: `save`, `save_buffered`, `save_last`)
- **Save Buffered & Keep Recording** (`save_and_continue`, aliases: `save_continue`, `save_and_keep_recording`, `save_buffered_and_keep_recording`, `extend`)
- **Finish & Save Clip** (`finish_clip`, aliases: `finish`, `finish_and_save_clip`)
- **Discard Clip** (`discard_clip`, aliases: `discard`, `cancel_clip`)
- **Reset Loop** (`reset_loop`, aliases: `reset`, `clear`, `clear_buffer`)
- **Stop Recording** (`stop_recording`, aliases: `stop`)
- **Get Status** (`get_status`, aliases: `status`, `is_recording`) — changes nothing; just returns `%looprec_is_recording`, `%looprec_is_extended`, `%looprec_buffered_ms`
- **LoopRec Control (Custom)** — optional configuration UI when you want a custom clip title or dynamic Tasker `%variables` (custom titles are marked manually edited so AI summaries never overwrite them)

### 2. Simple 1-Tap Shortcut Mode (`Action → App → Shortcut`)
1. In Tasker, choose **App → Shortcut**.
2. On the `Shortcut` row, tap the **magnifying glass icon (`🔍`)** on the far right *(note: the left tag icon `🏷️` opens Tasker's `Variable Select` list, whereas `🔍` opens installed app shortcuts)*.
3. Tap **`LoopRec: Start Loop Recording`**, **`LoopRec: Save Buffered`**, **`LoopRec: Save Buffered & Keep Recording`**, **`LoopRec: Finish & Save Clip`**, **`LoopRec: Discard Clip`**, **`LoopRec: Reset Loop`**, or **`LoopRec: Stop Recording`** — the `Shortcut` field populates immediately in one tap (also works with MacroDroid **Launch Shortcut**, Automate **App shortcut**, and home-screen pinned shortcuts).

### 3. Zero-Extra `System → Send Intent`
Set **Package** to `com.basilyok.looprec` (no extras needed) and **Action** to:
- `com.basilyok.looprec.action.START`
- `com.basilyok.looprec.action.SAVE_LOOP`
- `com.basilyok.looprec.action.SAVE_AND_CONTINUE`
- `com.basilyok.looprec.action.FINISH_CLIP`
- `com.basilyok.looprec.action.DISCARD_CLIP`
- `com.basilyok.looprec.action.RESET_LOOP` (or `CLEAR_BUFFER`)
- `com.basilyok.looprec.action.STOP`

### Returned Tasker Variables (Plugin Mode)
- `%looprec_status` (e.g. `recording_started`, `loop_saved`, `extended_capture_started`, `extended_clip_saved`, `extended_clip_discarded`, `buffer_reset`, `stopped`, `not_recording`, `background_start_blocked`)
- `%looprec_is_recording` (`true` / `false`)
- `%looprec_is_extended` (`true` / `false`)
- `%looprec_clip_id`, `%looprec_clip_name`, `%looprec_clip_path`, `%looprec_clip_duration_ms` (populated when saving a clip)
- `%errmsg` (populated on failure)

### Checking Whether LoopRec Is Recording
Tasker requires plugin output variables to be lowercase, so `%looprec_*` are **local** to the task that ran the LoopRec **Plugin** action (Shortcut and Send Intent actions return no variables). Two ways to check:

1. **In a task (toggle-style):** add `Plugin → LoopRec → Get Status` first, then branch:
   ```
   A1: Get Status                       (Plugin → LoopRec)
   A2: If %looprec_is_recording ~ true
   A3:   Save Buffered                  (Plugin → LoopRec)
   A4: Else
   A5:   Start Loop Recording           (Plugin → LoopRec)
   A6: End If
   ```
2. **Globally (any task/profile):** create a profile `State → Plugin → LoopRec Is Recording` (tick **Invert** for "not recording"). LoopRec tells Tasker the instant recording starts/stops. Use an Enter task `Variable Set %LoopRecRecording To 1` and an Exit task `Variable Clear %LoopRecRecording` — uppercase letters make it a global variable readable everywhere.

### Direct Broadcast / ADB Usage
```bash
# Zero-extra simple broadcast (uses current app settings):
adb shell am broadcast -a com.basilyok.looprec.action.SAVE_LOOP -p com.basilyok.looprec

# Or with optional custom clip title:
adb shell am broadcast -a com.basilyok.looprec.action.SAVE_LOOP \
  -n com.basilyok.looprec/.tasker.TaskerPluginReceiver \
  --es title "Quick Note"
```

### Android 14+ Background Start Note
Android enforces while-in-use microphone restrictions when launching a microphone foreground service from the background. To let Tasker **Start Loop Recording** while LoopRec is closed, open **LoopRec → Settings → Tasker & Automation** and grant **Display over other apps** (and set battery usage to **Unrestricted**).

## Building & Testing

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
```

Release APKs built via GitHub Actions (`.github/workflows/release.yml`) are signed with a persistent release keystore configured through repository secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`), so future releases install in-place over prior v2.x releases.
