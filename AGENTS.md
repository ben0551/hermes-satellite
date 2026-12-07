# AGENTS.md — installing Hermes Voice Satellite (for agents, including Hermes)

An agent asked to "install this" should work through this file in order and
verify each step before reporting success. A successful `adb install` does not
mean the app is listening — the last section is the definition of done.

If you are **Hermes**, see [Hermes-specific notes](#hermes-specific-notes):
the device is normally reachable through the `google-tv-adb` skill, not through
a device attached to a local adb server.

---

## 1. What this is, and what it is not

This repository contains **the app only**: "Hermes Voice Satellite", a
wake-word voice satellite for Android devices. It records on "Hey Jarvis",
sends the audio to a local server and speaks the reply.

It is **not** the server. The server (speech-to-text, action handling,
text-to-speech) is separate and must already be running and reachable at the
address in step 5. There are no credentials, keys, or server code in this repo,
and the agent must not go looking for them.

## 2. Compatibility

- Android phone, tablet, or Android TV / TV box.
- `minSdk 24` (Android 7.0), `targetSdk`/`compileSdk 33` (Android 13).
- Tested device: Samsung Galaxy Tab A7 (`SM-T505`, Android 12, tablet) —
  not a TV box; it runs the app as a normal Android tablet. Package
  `au.zozac.kitchensatellite`, versionName 0.1, debug build.
- The device and the server must be on the same network, or otherwise able to
  reach each other on the server port.
- Build: JDK 21, Android SDK platform 33 + build-tools 33.0.2.

## 3. Hermes-specific notes

If the agent running this is Hermes:

- Hermes ships a `google-tv-adb` skill whose helper resolves the adb binary
  itself and talks to named devices. Use it rather than assuming a local
  device is attached:

  ```
  python3 /opt/data/skills/nas-service-exposure/google-tv-adb/scripts/gtv.py -d fridge devices
  python3 /opt/data/skills/nas-service-exposure/google-tv-adb/scripts/gtv.py -d fridge install -r -g <apk>
  python3 /opt/data/skills/nas-service-exposure/google-tv-adb/scripts/gtv.py -d fridge launch au.zozac.kitchensatellite
  python3 /opt/data/skills/nas-service-exposure/google-tv-adb/scripts/gtv.py -d fridge shell '<command>'
  ```

  `-d fridge` is the kitchen device in the usual setup; `-d tv` is the other one.
  Check `devices` first rather than guessing which name is which.
- The agent runs inside a container/sandbox with its own filesystem. It must
  **not** modify host firewall rules, install system packages, or try
  `adb root`. If a step needs host-level changes, stop and report that instead
  of improvising.
- Hermes' own network access is not the device's. The agent reaching the
  server proves nothing about the tablet reaching it — that check has to run
  from the device (see troubleshooting).
- Put any files the agent creates in the workspace, not into the repo, unless
  it is a deliberate commit.

## 4. Prerequisite checks

Stop and report clearly if any check fails; do not work around a missing
prerequisite by guessing.

```bash
java -version                    # need JDK 21
adb version                      # adb on PATH (gtv.py can resolve it too)
adb devices                      # "device", not "unauthorized"
```

Device side:

- Developer mode enabled and network debugging on, if installing over the
  network rather than USB.
- If the entry says `unauthorized`, accept the RSA prompt on the device screen.
- If the device is not listed, connect to it directly:
  `adb connect <device-ip>:5555` (or use the skill's `pair` / `find-port`
  commands for that device).

Build environment, if `ANDROID_HOME` is not already set:

```
sdk.dir=/path/to/Android/sdk
```

written to `android/local.properties` (or export `ANDROID_HOME`). Platform 33
and build-tools 33.0.2.

## 5. Point it at the server (only if not the default)

The endpoint is hardcoded at
`android/app/src/main/java/au/zozac/kitchensatellite/SatelliteService.java:63`:

```java
public static final String SERVER = "http://192.168.8.100:8811/turn";
```

Change that one line if the server is elsewhere, then rebuild (step 6).

Cleartext HTTP is deliberately enabled (`android:usesCleartextTraffic="true"`)
because this is a LAN service. The device must be able to reach that host and
port; nothing about this app should be exposed beyond the local network.

### Network rules this does and does not require

- The **tablet/TV** needs outbound access to the server on port 8811. That is
  all the app needs.
- If the server runs on the **same machine the agent runs on**, that machine
  must allow inbound TCP 8811 **from the local network only** (its own firewall
  rule, LAN source range). Nothing else.
- Do not open 8811 to the internet, do not create a port forward, and do not
  expose ADB (5555) beyond the local network. If the device and the server are
  on different networks, fix the routing or VPN rather than exposing either
  service publicly.
- ADB is an agent-to-device channel on the local network. It is not part of the
  app and should not be left listening wider than needed.

## 6. Build

```bash
cd android
export JAVA_HOME=/path/to/jdk-21      # if java -version is not 21
./gradlew assembleDebug --no-daemon
```

Expected: `BUILD SUCCESSFUL` and
`android/app/build/outputs/apk/debug/app-debug.apk`.

- The repo carries a Gradle wrapper; the first build downloads the Gradle
  distribution (8.11.1), so it needs network once.
- Do not commit `local.properties`, `build/`, or `.gradle/` — all gitignored.
- A clean clone must build. If it only builds from a dirty working tree, that
  is a bug in the repo, not the environment.

## 7. Install

```bash
adb install -r -g android/app/build/outputs/apk/debug/app-debug.apk
```

`-g` grants runtime permissions at install. On a Google TV, if `adb install`
refuses, try `-t` (debug builds are test-only), or push the APK and install it
on the device.

Expected: `Success`.

If you get `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the package is installed with
a different signature: `adb uninstall au.zozac.kitchensatellite`, then install
again. This clears app data and the listening state resets.

## 8. Start listening

```bash
adb shell am start -n au.zozac.kitchensatellite/.MainActivity
```

Then tap **Start listening**. When working, the app shows:

```
listening for "Hey Jarvis" · mic ok · overlay ok
```

Tapping without a touchscreen (TV remote, no pointer):

```bash
adb shell uiautomator dump /sdcard/w.xml >/dev/null
adb shell cat /sdcard/w.xml | tr '>' '>\n' | grep -B1 -A1 'Start listening'
```

Read the `bounds="[x1,y1][x2,y2]"` of that node and tap its centre:

```bash
adb shell input tap <cx> <cy>
```

With the Hermes skill:

```bash
python3 /opt/data/skills/nas-service-exposure/google-tv-adb/scripts/gtv.py -d fridge shell '<same commands>'
```

## 9. Verify — three separate things

1. **Installed:** `adb shell dumpsys package au.zozac.kitchensatellite | grep -m1 versionName`.
2. **Service running, not just the activity:**

   ```bash
   adb shell dumpsys activity services au.zozac.kitchensatellite/au.zozac.kitchensatellite.SatelliteService
   ```

   Look for a `ServiceRecord` for
   `au.zozac.kitchensatellite/au.zozac.kitchensatellite.SatelliteService`.
3. **Actually hearing:** the user says the wake word and a sentence and the
   server log records the turn. If the agent has access to that log, it should
   show the transcript and a reply. If it does not, the strongest available
   check is the on-screen `listening for` state plus a spoken test by the user,
   and the report must say which of the three was verified.

Only report success when the service is registered **and** the listening state
is shown. A launched activity with no service is a failure, not a success.

## 10. Persistence and reboots

- The app starts its microphone service from the **Start listening** button.
  After `am force-stop` the service does not come back by itself; a cold
  launch only shows the UI. If the device stops responding, re-tap the button —
  do not assume a rebuild fixed it.
- `BootReceiver` restarts the service after a reboot **if it was left in the
  listening state**. Reboot and re-check if you rely on that.
- The TV may hand the screen to its photo/ambient screen. That does not stop
  the service; check the service, not the UI, when the screen looks closed.

## 11. Troubleshooting

| Symptom | Check |
| --- | --- |
| `adb devices` shows `unauthorized` | Accept the prompt on the device |
| Device not listed | Same network? `adb connect <ip>:5555`; skill `find-port`/`pair` for TV devices |
| Install fails with signature mismatch | Uninstall the package, install again (data cleared) |
| App opens, status stays `stopped` | Tap **Start listening**; grant mic and notification permissions |
| Status says mic not ok | Microphone permission denied; re-grant in device settings |
| Service absent after a restart | Re-tap Start listening; force-stop resets it |
| Listens, but every turn fails | Device cannot reach the server: same LAN, 8811 open to the LAN only, cleartext allowed, correct URL |
| Build fails on SDK | `local.properties` sdk.dir or `ANDROID_HOME`; platform 33 present |
| Build fails on JDK | Use JDK 21 |
| No sound on reply | Device media volume / output device; the app plays through MediaPlayer |

## 12. Uninstall / rollback

```bash
adb uninstall au.zozac.kitchensatellite
```

To install a different build: same signing key → `adb install -r`; different
key → uninstall first.

## 13. Do not

- Open any port to the internet, create port forwards, or expose ADB.
- Modify host firewalls or install system packages as part of this; use the
  environment as given and report if something is missing.
- Add credentials, API keys, or server code to the repo. There are none.
- Claim success from an install alone. Use the definition of done.

## 14. Definition of done

- [ ] Clean clone builds (`BUILD SUCCESSFUL`).
- [ ] `adb install -r -g` succeeds.
- [ ] App shows `listening for "Hey Jarvis" · mic ok · overlay ok`.
- [ ] `SatelliteService` appears in `dumpsys activity services`.
- [ ] A test utterance reaches the server and produces a reply — or the report
      states explicitly that this last step was not verified and why.