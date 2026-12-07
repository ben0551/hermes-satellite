# Hermes Voice Satellite

Wake-word voice app (Android TV box or tablet, not just the kitchen). Say
"Hey Jarvis", say what you need, and the device sends the audio to a local
server and speaks the reply back.

```
You: Hey Jarvis, add milk to the shopping list.
Device --audio--> server (whisper STT) --> action + reply --audio--> device speaks
```

## What's in here

```
android/
  app/src/main/java/au/zozac/kitchensatellite/
    MainActivity.java     start/stop listening UI
    SatelliteService.java mic capture, wake word, upload, playback
    BootReceiver.java     restart the service after reboot
```

## Installing

For an AI agent: point it at [`AGENTS.md`](AGENTS.md) and ask it to install
this. It carries the full runbook — prerequisites, build, install, starting
the listening service, and the traps that make a silent failure look like success.

## Build

Requirements: JDK 21, Android SDK with platform 33 and build-tools 33.0.2
(Android Studio or the command-line tools are both fine).

```bash
cd android
echo "sdk.dir=/path/to/Android/sdk" > local.properties   # or export ANDROID_HOME
./gradlew assembleDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`

The repo carries a Gradle wrapper; the first run downloads the distribution
(Gradle 8.11.1), so it needs network access once.

## Install

```bash
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```

`-g` grants the runtime permissions at install. On a Google TV, enable
developer mode and ADB, then run adb against the device.

## Run it

1. Open the app and tap **Start listening**; grant the microphone and
   notification permissions.
2. Status should read `listening for "Hey Jarvis" · mic ok · overlay ok`.
3. Say the wake word, then the whole sentence in one go. The server log shows
   what it heard; the reply is spoken on the device.

To make it start by itself after a reboot, leave it in the listening state —
the boot receiver relaunches the service if it was on.

## Point it at your server

The endpoint is hardcoded in `SatelliteService.java:63`:

```java
public static final String SERVER = "http://192.168.8.100:8811/turn";
```

Change it to your server's address. Cleartext HTTP is enabled on purpose for
LAN use, so the device must be able to reach that host and port.

## How it works

- Foreground microphone service. It ignores its own playback tail (500 ms
  settle), keeps 400 ms of audio before speech starts, and sends one WAV per
  utterance.
- Utterance ends after 1.8 s of silence, never before 1.2 s of speech, capped
  at 9 s. That is what keeps a pause mid-sentence from truncating it.
- Audio: 16 kHz mono, 16-bit PCM, WAV.
- The service is not exported; it is started by the app or the boot receiver.

## Notes

- Debug build: debuggable and signed with the SDK debug key. Fine for a device
  you own; it will not update over a release build and is not suitable for
  distribution.
- No credentials and no server code in this repo. The companion server
  (speech-to-text, action handling, text-to-speech) is kept separate.
- Permissions: microphone, internet, foreground service, overlay, notifications,
  boot completed.