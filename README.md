# Sorzor

## [Interactive preview](https://udaykiranjammula-alpha.github.io/sorzor/)

Voice input requires Android 12 or newer with an installed on-device recognizer. Otherwise type a command. Try “flashlight on” or “volume down”. Background commands start with “Hey Zor”.

Enable the text switch and save a Gemini key to send the current question. The microphone path stays local. Screen automation is disabled in this branch. Explicit voice previews and key tests require the switch. The debug APK built and verified. Offline speech still needs a device test.

<details><summary>Original release documentation and legacy setup</summary>


**Sorzor** is a native Android AI voice assistant featuring a holographic HUD interface, continuous background **"Hey Zor"** wake listening, and an autonomous vision + accessibility agent capable of operating apps across your whole screen.

## Features

- **Holographic Command Center & Floating HUD**
  - Custom animated `JarvisHudView` with sweeping radar scanner, orbiting energy nodes, and live voice-reactive waveform.
  - `HudBackdropView` atmospheric grid and framing reticles.
  - Glassmorphic `RecyclerView` chat cards (`ChatAdapter`) and keyboard-aware layout.
  - Floating **`S` ArcOrb** (`PhoneAccessibilityService`) that opens a translucent **Sorzor HUD** overlay (`QuickAssistActivity`) over any active app.
- **Background Voice & Cross-App Execution (`ZorBackgroundService`)**
  - Persistent `foregroundServiceType="microphone"` service that listens for **"Hey Zor"** / **"Zor"** across all apps and executes tasks directly over the active screen.
  - Adaptive noise-floor calibration and `VOICE_RECOGNITION` audio tuning (`VoiceInputHelper`), with seamless handoff between background listening and foreground UI.
- **Autonomous Whole-Screen Agent (`ScreenTaskAgent`)**
  - Observe → Think → Act loop combining `AccessibilityService` UI coordinate maps (`dumpScreenMap`), Android 11+ live screen capture (`captureScreenJpegBase64`), `GestureDescription` taps/swipes/long-presses, and `ACTION_IME_ENTER` text submission.
  - Live floating progress banner (`Zor (step/8): ... STOP`) while executing multi-step tasks.
- **Fast Voice & Cached Speech (`GeminiClient` & `VoiceOutput`)**
  - Single-call Gemini audio routing (`interpretAudio`) that transcribes, plans, and replies in one round-trip.
  - On-disk PCM audio cache (`tts_cache`) with multi-model TTS fallback and selectable voice profiles (`Charon`, `Zephyr`, `Aoede`, `Orus`, `Fenrir`, `Puck`, `Kore`) when Android has no local TTS engine.
- **App Launcher, Utilities & Root Controls**
  - Cached app catalog (`AppCatalog`) with normalized, word, and alias matching.
  - Offline hardware & intent controls (`DeviceController`): flashlight, battery, time/date, volume/ringer, media keys, dialer/SMS, timers, alarms, web search, and maps.
  - Optional allowlisted Magisk root commands (`RootController`): Wi-Fi, mobile data, Bluetooth, screen lock, and root check.

## Project Structure

```text
Sorzor/
├── app/src/main/
│   ├── AndroidManifest.xml
│   ├── java/com/uday/phoneai/
│   │   ├── service/
│   │   │   ├── AppCatalog.kt                # Cached launcher app discovery & aliases
│   │   │   ├── CommandExecutor.kt           # Unified intent & multi-step task router
│   │   │   ├── DeviceController.kt          # Offline hardware, audio, alarm & intent tools
│   │   │   ├── GeminiClient.kt              # Gemini text, single-call audio & vision API
│   │   │   ├── PhoneAccessibilityService.kt # Floating ArcOrb, gestures & screen capture
│   │   │   ├── PhoneNotificationListener.kt # Active notification reader
│   │   │   ├── RootController.kt            # Allowlisted Magisk root commands
│   │   │   ├── ScreenTaskAgent.kt           # Autonomous Observe-Think-Act screen loop
│   │   │   ├── VoiceInputHelper.kt          # Adaptive mic capture & "Hey Zor" wake filter
│   │   │   ├── VoiceOutput.kt               # Local TTS + cached Gemini TTS playback
│   │   │   └── ZorBackgroundService.kt      # Persistent background microphone service
│   │   └── ui/
│   │       ├── ChatAdapter.kt               # Glassmorphic user/Sorzor message cards
│   │       ├── HudBackdropView.kt           # Cosmic nebula, grid & corner HUD reticles
│   │       ├── JarvisHudView.kt             # Animated holographic waveform core
│   │       ├── MainActivity.kt              # Sorzor Command Center
│   │       ├── QuickAssistActivity.kt       # Translucent floating HUD overlay
│   │       └── SettingsActivity.kt          # Config, voice profile & permissions setup
│   └── res/                                 # Custom adaptive icons, drawables & layouts
├── gradle/wrapper/
├── build.gradle.kts
├── settings.gradle.kts
├── gradlew
└── gradlew.bat
```

## Build & Install

Requirements: **JDK 17** and **Android SDK (API 34)**.

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

On Windows PowerShell:

```powershell
.\gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

## Setup on Device

1. Open **Sorzor** and grant **Microphone** (and **Notifications** on Android 13+) when prompted.
2. Tap **Config**:
   - Paste your **Gemini API key**, test the connection, choose your preferred **Voice Profile**, and tap **Save Configuration**.
   - Enable **Whole-Screen Control** (Accessibility Service) for screen reading, floating **`S`** orb, gestures, and multi-step automation.
   - Enable **Notification Feed** (Notification Listener) if you want Sorzor to read active notifications.
3. Toggle **Zor Wake: On** to keep **"Hey Zor"** listening active both inside Sorzor and in the background across other apps.

</details>
