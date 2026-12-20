# LoopRec — Low-Power Rolling Audio Loop Recorder for Android

**LoopRec** is an Android ("audio dashcam") application built with Kotlin, Jetpack Compose, and Material 3 that continuously maintains a rolling circular audio buffer of the last **30 seconds to 60 minutes** and lets you save/export the active window at any moment without interrupting recording.

## Features

- **Retroactive Rolling Loop Buffer**: Continuously keeps only the configured window (e.g., `30s`, `1m`, `5m`, `15m`, `30m`, `60m`, or any custom 30-second increment) and automatically overwrites older audio.
- **Instant Non-Interruptive Export**: Tap **Save Last …** inside the app or **Save Loop** directly from the persistent lock-screen notification to mux a standard `.m4a` clip in milliseconds without pausing live audio capture.
- **Save & Keep Recording**: Tap **Save Last … & Keep Recording** (or **Save & Continue** in the notification) to start an extended clip that begins with the buffered last X and keeps growing with live audio until you tap **Finish & Save Clip** (or Discard). The rolling loop keeps running underneath, and Stop also saves an in-progress clip. Exports stream from disk, so even long clips use little memory.
- **Configurable Audio Quality Presets**:
  - **Eco Voice (Low)** — `16 kHz · Mono · 32 kbps AAC` (~0.23 MB/min · Lowest battery)
  - **Balanced (Standard)** — `24 kHz · Mono · 64 kbps AAC` (~0.46 MB/min · Low battery)
  - **High Clarity** — `44.1 kHz · Mono · 96 kbps AAC` (~0.69 MB/min · Moderate battery)
  - **Studio Stereo (Max)** — `48 kHz · Stereo · 128 kbps AAC` (~0.92 MB/min · Higher battery)
- **Built-In Saved Loops Library**: Play, scrub, rename, delete, share via `FileProvider`, or export `.m4a` recordings to device storage via Android's Storage Access Framework.
- **100% Offline Privacy**: Requests zero network permissions (`INTERNET` is omitted from `AndroidManifest.xml`).

## Battery Optimization Architecture

LoopRec is engineered specifically to minimize power consumption during hours of continuous background buffering:

1. **Hardware `MediaCodec` AAC-LC Offload**: Compresses PCM directly via the device's hardware AAC encoder rather than software encoding on the CPU.
2. **Coalesced 500ms Audio Reads (~2 CPU Wakeups/sec)**: Allocates a 2-second internal `AudioRecord` kernel buffer so the reader thread sleeps in 500ms intervals when the screen is off or level metering is disabled—25× fewer wakeups than typical 20ms recorder loops.
3. **Zero-GC Hot Path & Batched 256 KB Slab Ring Buffer**: Encoded AAC frames accumulate in a pre-allocated, zero-allocation active memory slab (`< 1 MB` RSS footprint to avoid Android `lmkd` pressure) and flush sequentially to cache storage only once every ~32–65 seconds, keeping flash storage asleep >99.9% of the time.
4. **Zero Background UI / Notification Polling**:
   - Foreground notification uses Android's native SystemUI `setUsesChronometer(true)` (`0` periodic `NotificationManager.notify()` IPC wakeups).
   - When the app leaves the foreground (`ON_STOP`) or `ACTION_SCREEN_OFF` fires, the UI telemetry coroutine suspends completely (`0 Hz` timer ticks and `0` PCM amplitude scans).
5. **Low-Battery Guard & OLED Pure Black Mode**: Automatically stops (and optionally auto-saves the rolling buffer) on `ACTION_BATTERY_LOW`, and uses true `#000000` dark surfaces to turn off OLED pixels while the app is open.

## Building & Testing

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Debug APK output: `app/build/outputs/apk/debug/app-debug.apk`
