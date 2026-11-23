# Phase 0 — ANCS spike: runbook & results

Goal: one real iPhone notification decoded in the watch's logcat, over a bond that survives a reboot,
plus a first look at reconnection (PLAN.md §5, §1.4).

## What's built

| Piece | Where | Status |
|---|---|---|
| Watch spike app (GATT server, advertiser, ANCS client, FGS, boot restart, watchdog) | `wearApp/` (package `com.example.treaty.wear`) | builds on Linux |
| ANCS / CTS codecs + 10 golden-byte tests | `wearApp/src/main/.../AncsSpikeCodec.kt`, `wearApp/src/test/...` | green |
| ADB facts + always-connected hardening | `tools/watch-facts.sh`, `tools/watch-setup.sh` | syntax-checked, not yet run on the watch |
| iOS fallback app (pair, RequiresANCS, restoration, auto-reconnect, debug log) | `iosApp/iosApp/Spike/`, `iOSApp.swift`, `Info.plist` | **not compiled yet (needs the Mac)** |

## Runbook

### 1. Connect the watch (Linux)
Watch: Settings → Developer options → **Wireless debugging** on → "Pair new device".
```bash
~/Android/Sdk/platform-tools/adb pair <ip>:<pair-port>     # once, enter the code
~/Android/Sdk/platform-tools/adb connect <ip>:<port>
tools/watch-facts.sh                                       # → docs/progress/phase0-watch-facts.txt
tools/watch-setup.sh                                       # build, install, grant, exempt, launch
~/Android/Sdk/platform-tools/adb logcat -s TetherSpike
```
Expect: `service created`, `GATT server: service added status=0`, `advertising LOW_LATENCY`.

### 2a. Pair without writing iOS code (try first)
1. iPhone: install **nRF Connect**, scan. The watch shows as an unnamed device advertising `7B370001-…`.
2. Connect → expand the service → read characteristic `7B370002-…`. Both devices show a pairing prompt; accept both.
3. iPhone: Settings → Bluetooth → (i) next to the watch → turn **Share System Notifications** on, if shown.
4. Watch log should show: `bond …: bonding -> bonded`, `client: MTU=…`, `discovered … ANCS=yes AMS=… CTS=…`,
   `CTS iPhone time: …`, `subscribed to ANCS NotificationSource`.
5. Send yourself a WhatsApp / iMessage → `ANCS ADDED uid=… cat=Social … app=… title="…" msg="…"`.

If ANCS shows `NO`, or nothing arrives after subscribing, use 2b.

### 2b. Pair with the spike app (also needed for the reconnect tests)
1. iPhone: Settings → Bluetooth → forget the watch if 2a paired it. Watch: Settings → Connections → Bluetooth → unpair the iPhone if listed.
2. Mac: open `iosApp/iosApp.xcodeproj` in the Xcode version that supports your iOS 27 beta.
   Signing & Capabilities → Team = your Personal Team (sets `TEAM_ID` → unique bundle id `com.example.treaty.tether<TEAM>`).
3. **Capability check (R6):** add **HealthKit**, and confirm **Background Modes → Uses Bluetooth LE accessories** is ticked
   (it comes from Info.plist). Note whether Xcode signs with a Personal Team. Remove HealthKit again afterwards if it blocks signing.
4. Run on the iPhone → allow Bluetooth → accept pairing → **allow notifications** prompt (from RequiresANCS).
   The app log should show `Info = [01]` and `ANCS authorized: true`.

### 3. Done checks
| # | Check | How | Result |
|---|---|---|---|
| 1 | Unit tests + APK | `./gradlew :wearApp:testDebugUnitTest :wearApp:assembleDebug` | ✅ 10/10, APK built |
| 2 | Live notification decoded | step 2a/2b, logcat line `ANCS ADDED … title=… msg=…` | ☐ |
| 3 | Bond survives watch reboot | `adb reboot` → reconnect ADB → log shows `boot/update: starting service`, link up, next notification arrives with no manual step | ☐ |
| 4 | Out-of-range reconnect | walk away ~2 min (or iPhone BT off/on) → time until `link up` in the watch log | ☐ ___ s |
| 5 | iOS restoration | spike app → "Simulate system kill" → lock phone → send notification + walk out/in of range → app log shows `relaunched by iOS for Bluetooth restoration` / `willRestoreState` | ☐ |

## Findings (fill in during the run)
- Watch: **SM-R870 (Galaxy Watch4 44 mm)**, Android **14 / API 34** (Wear OS 5), One UI Watch 6 (`ro.build.version.oneui=60000`),
  build `AW2E.240318.016.R870XXU1IXK1`, security patch 2024-10-01. Health Services package present.
  → permission model: `BODY_SENSORS` (not yet `android.permission.health.*`, which is API 36+).
- Existing bonds on the watch (2026-11-23):
  - **Xiaomi 11i**, Classic+LE, flagged `COMPANION_PRIMARY`. The old Android companion phone is still bonded.
  - **"iPhone"**, Classic+LE (`DUAL`), with Handsfree/PBAP/MAP profiles. A Classic bond already exists.
    LE pairing may reuse it (cross-transport key derivation) or conflict. If you see `auth failure while bonded`,
    forget the pairing on both sides and pair again through Tether.
- **Watch clock is wrong: shows 2024-11-04 09:03 IST while real time is 2026-11-23 19:26 IST (about 2 y 19 d behind).**
  `auto_time=1`, but there's no NTP server, the network-time suggestion history is empty, and
  `network_time_update_service` isn't present. Without the companion phone nothing sets the time.
  - **Fixed 2026-11-23 19:38** with `tools/watch-time-sync.sh` (`cmd time_detector suggest_network_time` from the NTP-synced
    Linux host): watch − host = 0 s, ±96 ms. Re-run it whenever ADB is connected; the watch has no ongoing time source.
  - Impact: notification dates and health-sample timestamps from the watch clock are wrong until fixed.
    M6 must stamp samples using the CTS-derived offset.
- Install/launch: the first install crashed (package mismatch between the manifest's relative names and the Kotlin
  package). Fixed by moving to `com.example.treaty.wear.spike`. The `MY_PACKAGE_REPLACED` auto-start works.
  Service up, GATT server added, LOW_LATENCY advertising started without errors.
- Hardening applied: deviceidle whitelist ✔, standby bucket 5 (EXEMPTED) ✔, RUN_ANY_IN_BACKGROUND allow ✔,
  auto-revoke ignore ✔. USE_FULL_SCREEN_INTENT stays `default`: the permission isn't declared in the spike, so it's added in M4.
- Pairing path that worked (2a / 2b), and the prompts seen on each device: 
- MTU negotiated: 
- AMS present / CTS present: 
- CTS iPhone time vs watch time (drift): 
- Personal Team: HealthKit capability OK? Background Modes OK? 
- Reconnect timings: 
- Surprises: 

## Branding (added during Phase 0)
- App icon + splash from the "Tether app icon" design (master artboard A), generated by `tools/icon/generate_icons.py`.
  - **Watch:** adaptive icon (navy background + glyph at 72 % of the safe zone) with a themed-icon monochrome layer,
    a white notification silhouette, and an animated Android 12+ splash (watch and phone pop in, the tether draws, the knot ties it, 850 ms).
    Verified on the watch: the splash window shows and the glyph renders correctly.
  - **iOS:** 1024 px light / dark / tinted app icons and a navy launch screen with the glyph
    (`UILaunchScreen` in Info.plist; generated launch screen turned off). Not yet built in Xcode.

## Verdict
☐ GO → M1  ☐ NO-GO → re-plan (record why)
