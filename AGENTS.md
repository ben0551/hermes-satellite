# AGENTS.md — install runbook for agents

An agent asked to "install this" should work through the steps below, in order,
and verify each one before reporting success. Do not skip the verification
steps: a successful `adb install` does not mean the app is listening.

## What this is

An Android app (Java, Gradle) called Kitchen Satellite. It listens for the wake
word "Hey Jarvis", records the following sentence, sends it to a local server,
and speaks the reply. This repo contains **the app only** — the server it talks
to is separate and must already be running and reachable.

Target: an Android device (TV box or tablet) with ADB access, ideally the same
network as the server.

## Prerequisite checks

Run these and stop with a clear report if any fails:

```bash
java -version                 # need JDK 21 (any 21 works)
echo "$ANDROID_HOME"          # or provide local.properties with sdk.dir
adb version                   # adb must be on PATH
adb devices                   # device listed as "device", not "unauthorized"
```

If the device is not listed, enable developer options + network debugging on it
and `adb connect <device-ip>:5555`. An "unauthorized" entry needs the prompt
accepted on the device screen.

If `ANDROID_HOME` is unset, create `android/local.properties` with:

```
sdk.dir=/path/to/Android/sdk
```

(platform 33 and build-tools 33.0.2; the SDK can also be found at
`$ANDROID_HOME` or passed via `ANDROID_HOME`.)

## Point it at the server (only if not the default)

The default endpoint is hardcoded in `android/app/src/main/java/au/zozac/kitchensatellite/SatelliteService.java:63`:

```java
public static final String SERVER = "http://192.168.8.100:8811/turn";
```

If the user gave a different address, edit that one line, then rebuild.
Cleartext HTTP is enabled on purpose for LAN use.

## Build

```bash
cd android
export JAVA_HOME=/path/to/jdk-21     # if java -version does not show 21
./gradlew assembleDebug --no-daemon
```

Expected: `BUILD SUCCESSFUL`, and the APK at
`android/app/build/outputs/apk/debug/app-debug.apk`.

The first run downloads the Gradle distribution, so it needs network access.
Do not commit `local.properties`, `build/`, or `.gradle/` (already gitignored).

## Install

```bash
adb install -r -g android/app/build/outputs/apk/debug/app-debug.apk
```

`-g` grants the runtime permissions at install. If the device is a Google TV
and `adb install` is refused, use `adb install -r -t` if the build is
test-only (debug builds are), or push the APK and run `pm install` on the
device.

## Bring it up and start listening

```bash
adb shell am start -n au.zozac.kitchensatellite/.MainActivity
```

Then tap **Start listening**. The app shows `listening for "Hey Jarvis" · mic ok · overlay ok`
when the microphone service is running.

To tap it without a screen reader, dump the UI and tap the button:

```bash
adb shell uiautomator dump /sdcard/w.xml >/dev/null
adb shell cat /sdcard/w.xml | tr '>' '>\n' | grep -B1 -A1 'Start listening'
```

Parse the `bounds="[x1,y1][x2,y2]"` of that node and tap its centre:

```bash
adb shell input tap <cx> <cy>
```

## Verify it is actually listening

Check the service is registered, not just the activity:

```bash
adb shell dumpsys activity services au.zozac.kitchensatellite/au.zozac.kitchensatellite.SatelliteService
```

Look for a `ServiceRecord` for `au.zozac.kitchensatellite/au.zozac.kitchensatellite.SatelliteService`.
Then confirm the on-screen text says `listening for`. Only report success when
both hold.

## Known traps

- **After `adb shell am force-stop` the service does not come back by itself.**
  The app starts it from the Start listening button; a cold launch alone only
  shows the UI. If the fridge is deaf, re-tap the button.
- **`am start` alone is not the service.** The activity and the foreground
  microphone service are separate; verify the service record.
- The TV may hand the screen to its photo/ambient screen. That does not stop
  the service, but the app may look closed — check the service, not the UI.
- If the device cannot reach the server, the mic still listens but every turn
  fails. Check reachability from the device (same LAN, port open, cleartext
  allowed).
- No credentials, keys, or server code are in this repo. If the agent needs
  the server, that is a separate deployment.

## What "done" looks like

- APK builds from a clean clone.
- `adb install -r -g` succeeds.
- App shows the listening state and the SatelliteService is registered.
- The user has said the wake word at least once and the server log showed the
  transcript.