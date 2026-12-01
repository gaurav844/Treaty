# Phase 0 — ANCS spike: runbook & results

Goal: one real iPhone notification decoded in the watch's logcat, over a bond that survives a reboot,
plus a first look at reconnection (PLAN.md §5, §1.4).

## What's built

| Piece | Where | Status |
|---|---|---|
| Watch spike app (GATT server, advertiser, ANCS client, FGS, boot restart, watchdog) | `wearApp/` (package `com.example.treaty.wear`) | builds on Linux |
| ANCS / CTS codecs + 10 golden-byte tests | `wearApp/src/main/.../AncsSpikeCodec.kt`, `wearApp/src/test/...` | green |
| ADB facts, hardening, clock sync, reconnect timer | `tools/watch-facts.sh`, `watch-setup.sh`, `watch-time-sync.sh`, `watch-reconnect-timer.sh` | run on the watch (timer not yet used) |
| iOS fallback app (pair, RequiresANCS, restoration, auto-reconnect, debug log) | `iosApp/iosApp/Spike/`, `iOSApp.swift`, `Info.plist` | runs on iOS 27.3 (Mac session 2026-11-24) |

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
| 2 | Live notification decoded | step 2a/2b, logcat line `ANCS ADDED … title=… msg=…` | ✅ 2026-11-24 (path 2b): live WhatsApp decoded; 102 notifications decoded on the 20:41 reconnect |
| 3 | Bond survives watch reboot | `adb reboot` → reconnect ADB → log shows `boot/update: starting service`, link up, next notification arrives with no manual step | ✅ **2026-12-01 19:43 (Android 16, iOS app expired):** reboot 19:43:29 → iPhone LE reconnect 19:45:04 → `BOOT_COMPLETED` 19:45:32 → service up + ANCS subscribed 19:45:50 (**+2 min 21 s**, boot-bound; +1 s after the service started). Bond kept (`le_linkkey_known:T`, persistent), no manual step. Live WhatsApp decoded 19:59:56 (~1.5 s after it was sent). Clock offset 0 s. (Earlier: ❌ 2026-11-24 20:44, LE keys lost before the pairing fix; ✅ BT toggles 21:03 and 2026-12-01 19:27, +0.8 s.) |
| 4 | Out-of-range reconnect | `tools/watch-reconnect-timer.sh`: walk away ~2 min, press Enter when back → time until `link up` | ✅ **2026-12-01 20:41 walk (Android 16, iOS app expired):** out of range 20:42:44.7 (supervision timeout; Tether noticed in 0.15 s, re-advertised + re-armed the background connect) → edge flap 20:42:50 (1.4 s link) → back in range: iPhone reconnected 20:44:19.0 → ANCS subscribed 20:44:21.5 (**+2.4 s after the link**) → live WhatsApp decoded 20:45:18. Caveat: no exact return-to-range mark (the app-open mark came before leaving); the user walked straight back and saw "Linked" within seconds, so well inside 30 s. (Earlier 20:03 walk lost to an adb drop + OTA reboot.) |
| 5 | iOS restoration | spike app → "Simulate system kill" → lock phone → send notification + walk out/in of range → app log shows `relaunched by iOS for Bluetooth restoration` / `willRestoreState` | ✅ 2026-11-24 (Mac session): link stays up while the app is killed, iOS restores it |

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
- **Watch OS update (installed ~2026-11-24 19:26):** build `…R870XXU1IXK1` → `…R870XXU1IYI1`, security patch 2024-10-01 → 2025-08-01,
  still Android 14 / API 34 (not a major version jump). After it: hardening intact (deviceidle whitelist, bucket 5,
  RUN_ANY_IN_BACKGROUND allow, auto-revoke ignore), runtime permissions still granted, ANCS works.
- Pairing path that worked: **2b** (iOS spike app on iOS 27.3, Mac session). Re-pair at 19:43 went through iOS Settings:
  Classic SSP "just works", then a second numeric-comparison pairing (code shown on both devices).
- MTU negotiated: **517** (both as GATT server and client), LE data length 27 → 251.
- AMS present / CTS present: **yes / yes** (iPhone exposes 11 services, ANCS included).
- CTS iPhone time vs watch time (drift): **0 s** (20:41:41 on both). The watch clock also survived the 20:44 reboot (1 s off;
  re-synced to 0 s with `tools/watch-time-sync.sh`).
- Personal Team: HealthKit capability OK? Background Modes OK? ⟨from the Mac session⟩
- Reconnect timings (2026-11-24 20:41, iPhone back after an LE drop, bond intact):
  LE ACL up 20:41:32.4 → `link up` 20:41:40.3 (**+7.9 s**, the server callback is late) → ANCS subscribed 20:41:41.3 (**+8.9 s**).
- **iOS app expiry (Personal Team):** after a few days the iPhone app stops launching ("Tether is no longer available"):
  free-team provisioning profiles last 7 days. With the app dead nothing on the iPhone opens the LE link, so the watch
  just advertises and gets no ANCS, even though the bond is fine. Fix for now: re-run from Xcode (re-signs for 7 days,
  keeps the app's data). For always-connected this needs a paid developer account (1-year profiles) or a watch-initiated
  reconnect that works without the iOS app (to test).
- **iOS system connect without the app** (2026-12-01 19:08, app expired): tapping the watch in iPhone Settings → Bluetooth
  opens a **Classic (BR/EDR) link only**: SDP, RFCOMM and HFP (the watch as hands-free client). No LE link, no ATT channel,
  so Tether's GATT server never sees a connection and there's no ANCS. iOS on its own does not give us notifications;
  something has to open the LE link (the iOS app today).
- **Watch-initiated reconnect works without the iOS app** (2026-12-01, iOS app expired, tested with a temporary adb-triggered probe):
  - GATT over the Classic link: impossible on this watch. Its stack has no ATT-over-BR/EDR channel
    (`L2CA_ConnectReq: no RCB, PSM=0x1f`, status 133).
  - LE `connectGatt(autoConnect = true)` to the bonded iPhone: **works**. 19:13:52 request → 19:14:08 LE link (+16 s,
    background scan) → encrypted with the stored keys, no prompt → MTU 517 → ANCS/AMS/CTS present → subscribed
    19:14:11 (+19 s) → 154 notifications decoded in the first minute, link still up at +90 s. CTS drift 0 s.
  - The first try failed with status 1 (invalid handle) on every op: the watch had **cached** the iPhone's GATT
    table and the handles had moved; iOS then dropped the idle link after 11 s. Fix (in the spike): on status 1,
    refresh the GATT cache (hidden `BluetoothGatt.refresh()`) and discover again, once per connection.
  - So the iOS app is only needed for the first pairing (and later for HealthKit). ANCS/AMS/CTS keep working
    after the 7-day Personal Team expiry, as long as the watch opens the link.
  - Made automatic (same day): while the link is down the watch both advertises (for the iOS app) and keeps a
    background LE connect pending to the bonded iPhone (saved address, else the bonded device with Apple's iAP2
    SDP record). Whichever side connects first, the same ANCS client runs on the link. **Proposed for PLAN.md §1.4.**
  - Android 16 quirk: when the iPhone connects first while the background connect is pending, the stack marks the
    pending client connected but the app never gets the callback (no ANCS for 2 min, 19:24). Fix: on link up from
    the server side, replace the silent pending client with a direct connect.
  - BT toggle 19:27, iOS app expired: BT on 29.21 → iPhone connected first 29.64 → ANCS subscribed **29.98 (+0.8 s)**.
    Note that iOS reconnects to the watch by itself after a BT toggle, but after the 19:00 reboot it did not
    (8+ min advertising, no connection) until the watch connected (19:12). Both paths are needed.
- **Pairing without any iOS app** (2026-12-01 21:05–21:15, after *Forget This Device* on the iPhone and unpairing on
  the watch):
  - nRF Connect (path 2a): **failed**. It connected (21:09:12, random address), but no read of the encrypted Info
    characteristic reached the watch and no pairing request came from the iPhone. The watch's 15 s `createBond()`
    fallback sent an SMP Security Request twice; iOS answered `PAIRING_FAILED` within 40–75 ms both times.
  - iPhone Settings → Bluetooth → Other Devices → the watch (Classic SSP, numeric comparison): **works**. The bond is
    `DUAL`, `le_linkkey_known:T`, `BOND_TYPE_PERSISTENT` under the iPhone's identity address (LE keys derived via
    CTKD). iOS opened the LE link itself at 21:14:53 → ANCS subscribed 21:14:57, notifications decoded. BT toggle
    after: ANCS back in 1.5 s, bond still persistent.
  - Before the re-pair the old bond had shown `BOND_TYPE_UNKNOWN` (it was `PERSISTENT` at 19:45; changed around
    the OTA), though it kept working. Worth watching in M2.
- Watch OS update #3 (installed by itself 2026-12-01 ~20:32, boot reason `reboot,ota`): BP2A.250325.020.R870XXS2JZG3,
  Android 16, patch 2026-08-05. Tether came back with no manual step: `BOOT_COMPLETED` 20:35:13 → ANCS subscribed
  20:35:16.9 (+3.3 s). Bond kept again. Auto-updates can reboot the watch at any time, so boot recovery matters.
- Watch OS update #2 (seen 2026-12-01): BP2A.250325.020.R870XXU1JYK4, **Android 16 / API 36**, patch 2025-10-01.
  Tether kept working: installed app, permissions and the iPhone bond all survived.
- Boot: service started 2 min 37 s after boot (`BOOT_COMPLETED` is delivered late on this watch).
- Surprises:
  - ANCS category **12** (not in Apple's spec, 0–11) for a WhatsApp *active call*: new on iOS 27? Decode as Unknown, don't drop.
  - Pre-existing notifications: iOS sent ~100 at subscribe time; the "fetch at most 10" cap didn't hold, so M3 needs a real limit.
  - After the iPhone dropped LE at 20:28:33 (Classic stayed up), the watch took **8 min** to notice: no disconnect callback, and
    the watchdog's `getConnectedDevices(GATT/GATT_SERVER)` still listed the iPhone (ATT over the Classic link?). M2 must track
    the LE link itself instead.

### Bond loss (19:39 and on the 20:44 reboot): root cause
Evidence: `dumpsys bluetooth_manager` bond events and `shim::legacy::record` (security records), 2026-11-24.
- **The LE keys are never written to persistent storage; only the Classic link key is.**
  - After the 19:43 re-pair the iPhone record was `DUAL`, `le_linkkey_known:F`, `bond_type:BOND_TYPE_UNKNOWN`,
    while LE encryption worked (key held in memory only).
  - After the reboot the same record loaded as `BR_EDR`, `bond_type:PERSISTENT`, `le_linkkey_known:F`.
    The Xiaomi record, by comparison, keeps `le_linkkey_known:T`.
- What happens next: the iPhone reconnects from a resolvable random address, the watch has no LTK for it, and
  iOS drops the link after ~0.5 s (`REMOTE_USER_TERMINATED`). The watch logs this 11× in 30 s after boot, and the same pattern
  shows at 19:40:32 after the BT toggle. iOS reports this as "Peer removed pairing information".
- So any Bluetooth stack restart (BT toggle, reboot) loses the LE bond. It's not specific to the app kill.
- **Not caused by Tether:** the code never calls `removeBond`, and the stack logged no watch-initiated pairing around 19:40.
  One open question: the second pairing at 19:43:26.666 (bond reset, then `IDLE => WAIT_LOCAL_IOCAPS`) looks locally initiated.
  Tether's logs from then had scrolled out of the 1 MiB buffer, so it's unconfirmed whether `AncsSpikeClient`'s
  `createBond()` (only called when `bondState != BONDED`) or the system did it.
- Likely mechanism (unconfirmed): the bond ends up as a Classic SSP bond whose LE keys come from cross-transport
  derivation, and that LE key isn't persisted (the `TEMPORARY`/`UNKNOWN` bond type).
- **Clean re-pair (20:56, both sides forgotten, then pairing from the spike app).** It turned into a pairing storm:
  1. 20:56:21: the iPhone did a Classic SSP "just works" pairing, plus cross-transport LE keys. iOS goes through Classic first.
  2. 20:56:24: the watch *system* (not Tether) reset that bond and started its own numeric-comparison pairing,
     which timed out on confirmation (`AUTH_FAILURE`).
  3. 20:56:28 and 20:56:40: **Tether called `createBond()` while pairing was already in progress** (it treated
     `BONDING` as not bonded). This aborted the iPhone's LE SMP pairing (`SMP_NUMERIC_COMPAR_FAIL`, then `SMP_PAIR_FAIL_UNKNOWN`).
  4. 20:56:46: a Classic numeric-comparison pairing was accepted and kept. The record became `DUAL`, LE key known.
  - **Fix:** `AncsSpikeClient` no longer starts pairing. The iPhone owns it (reading the encrypted Info char triggers it).
    The watch calls `createBond()` only if the bond is still `NONE` after 15 s (`BOND_FALLBACK_MS`).
- **Result: the bond now persists.** Bluetooth toggle over ADB at 21:02:56 (off) → 21:03:02 (on), with no pairing events:
  - record: `DUAL`, `le_linkkey_known:T`, `bond_type:BOND_TYPE_PERSISTENT`. The stale random-address record is gone.
  - BT on 21:03:05.19 → `link up` 21:03:06.37 (**1.2 s**) → ANCS subscribed 21:03:06.86 (**1.7 s**), notifications decoded.
  - Likely difference from the failed bonds: this time pairing finished in one go, so the LE key was saved. Earlier, a second
    pairing raced it and left the bond `UNKNOWN` (in memory only).
- **Lessons for M2:**
  - Never start pairing from the watch while a bond is `BONDING`.
  - Treat a key-less record (`REMOTE_USER_TERMINATED` within 0.5 s, repeated) as "re-pair needed" and tell the user.
  - Keep a host-side log capture during tests (the watch's 1 MiB buffer rolls over in about 10 min).

## Branding (added during Phase 0)
- App icon + splash from the "Tether app icon" design (master artboard A), generated by `tools/icon/generate_icons.py`.
  - **Watch:** adaptive icon (navy background + glyph at 72 % of the safe zone) with a themed-icon monochrome layer,
    a white notification silhouette, and an animated Android 12+ splash (watch and phone pop in, the tether draws, the knot ties it, 850 ms).
    Verified on the watch: the splash window shows and the glyph renders correctly.
  - **iOS:** 1024 px light / dark / tinted app icons and a navy launch screen with the glyph
    (`UILaunchScreen` in Info.plist; generated launch screen turned off). Not yet built in Xcode.

## Verdict
**GO (2026-12-01, 20:55).** The core assumption holds: a third-party app on the standalone watch gets ANCS (plus AMS and
CTS) from iOS 27.3 and decodes live notifications. All done checks pass:
- #1 tests + APK; #2 live notifications decoded; #5 iOS restoration.
- #3 bond survives a real reboot and three OS updates (one an unattended OTA); link back 1–3 s after the service starts.
- #4 out of range and back: link and ANCS back within seconds, notification delivered.

The bond-loss blocker (racing pairings) is understood and fixed. A bigger result than planned: after the first pairing
the link no longer needs the iOS app, because the watch can reconnect to the iPhone itself, so the 7-day Personal Team
expiry doesn't stop notifications.

Carried into M1/M2, not blockers:
- PLAN.md §1.4 change: both sides reconnect (watch background connect + advertising). Needs approval.
- Android 16 quirks: stale GATT cache (refresh on invalid handle), pending client never called back when the iPhone
  connects first (swap for a direct connect), no ATT over BR/EDR.
- Watchdog blind to an LE drop while Classic is up; pre-existing notification cap; ANCS category 12; late `BOOT_COMPLETED`.
- Personal Team HealthKit / Background Modes answer still to fill in from the Mac session; the iOS app needs re-signing
  every 7 days (or a paid account) for anything beyond ANCS/AMS/CTS.

☑ GO → M1  ☐ NO-GO → re-plan (record why)
