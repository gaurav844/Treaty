# Tether — Implementation Plan

Galaxy Watch 4 (Wear OS) ⇄ iPhone 15 Pro (iOS 27 beta) over standard Apple BLE services
(ANCS / AMS / CTS) plus one custom GATT service for fitness sync.

Status: **APPROVED 2026-11-23** — `iosKit` module, drift-only CTS. Phase 0: **GO** (2026-12-01).
**Approved 2026-12-01:** watch-only until M6; the iOS app arrives with fitness sync (§0, §6). Pairing is done from iPhone Settings (§1.4).
Personal-use app: the goal is a seamless, always-connected link (see §1.4). No git operations unless explicitly requested.
Date: 2026-11-23

---

## 0. Decisions & constraints (from clarifying questions)

| Topic | Decision | Consequence |
|---|---|---|
| iOS build | Mac + Xcode, **free Apple ID (Personal Team)** | Builds expire every **7 days** → re-sign routine. Max 3 sideloaded apps. HealthKit + Background Modes must be confirmed as Personal-Team capabilities in Phase 0 (secondary sources say yes). The Linux box builds the watch app only. |
| Watch state | **Standalone** (no Android phone, no Galaxy Wearable) | No phone-bridged notifications to collide with. Watch time comes only from Wi-Fi NTP or manual setting (see CTS risk). Bonding happens directly with the iPhone. |
| Scaffold | **Reuse this "Treaty" KMP template**, keep the project name | `androidApp/` becomes `wearApp/`. The app is *branded* Tether. Packages are `app.tether.*` (decided in M1, §9). |
| Fitness granularity | **Raw samples** | Every HR sample and every step-count interval Health Services delivers is stored and synced, then de-duplicated in HealthKit via sync identifiers. |
| Out of scope | Message replies, SMS, call audio | Calls: accept/reject only. Audio stays on the iPhone. |
| iOS app scope *(2026-12-01)* | **Only for fitness sync (M6).** Notifications, calls, media and time use iOS's own ANCS/AMS/CTS, and Phase 0 showed the watch keeps that link up with no iOS app after the first pairing (§1.4). | M1–M5 are watch-only and built on Linux; no Mac needed until M6. The 7-day re-sign only pauses fitness sync. First pairing is done from iPhone Settings → Bluetooth, no app at all (§1.4, verified 2026-12-01). |

---

## 1. Architecture

### 1.1 One BLE link, four roles

```
          iPhone 15 Pro                                   Galaxy Watch 4
 ┌──────────────────────────────┐   single LE link    ┌───────────────────────────────┐
 │ Tether iOS app               │◀═══════════════════▶│ Tether wear app (FGS)         │
 │  • LL central (connects)     │   bonded, encrypted │  • LL peripheral (advertises) │
 │  • GATT CLIENT of Tether svc │──── fitness ───────▶│  • GATT SERVER: Tether svc    │
 │                              │                     │                               │
 │ iOS system                   │                     │                               │
 │  • GATT SERVER: ANCS/AMS/CTS │◀─── notifs/media ───│  • GATT CLIENT: ANCS/AMS/CTS  │
 └──────────────────────────────┘                     └───────────────────────────────┘
```

* **Watch advertises** the Tether service UUID plus a **128-bit Service Solicitation** (AD type `0x15`) for ANCS
  (`7905F431-B5CE-4E99-A40F-4B1E122D00D0`).
* **iPhone app scans and connects** with `CBConnectPeripheralOptionRequiresANCS = true`. iOS then shows its
  "allow notifications" prompt and lists the watch under Settings → Bluetooth with *Share System Notifications*.
* After the link comes up, the watch opens a **GATT client on the same link**
  (`device.connectGatt(ctx, false, cb, TRANSPORT_LE)` using the `BluetoothDevice` from the server's
  `onConnectionStateChange`). It then discovers ANCS/AMS/CTS on the iPhone.
* Bonding: the Tether characteristics need encryption (`PERMISSION_READ_ENCRYPTED` / `WRITE_ENCRYPTED`). Either the
  iPhone's first read or the watch's first ANCS access, which returns *Insufficient Authentication*, triggers SMP pairing.
  If needed, the watch calls `createBond()` explicitly.

### 1.2 iOS background model

* `UIBackgroundModes = bluetooth-central`.
* `CBCentralManager` is created **at launch** with `CBCentralManagerOptionRestoreIdentifierKey = "tether.central"`.
  It is wired from `iOSApp.swift` through `@UIApplicationDelegateAdaptor` so `willRestoreState` arrives before anything else.
* Reconnect strategy: on disconnect, immediately call `connect(peripheral)` again. The call stays pending with no
  timeout, so iOS reconnects when the watch advertises again, even while the app is suspended or relaunched by restoration.
* ANCS itself is served by iOS. Once bonded, notifications reach the watch whenever the link is up, whether or not
  the Tether app is running. The **app only matters for keeping/re-establishing the link and for fitness sync.**
* Known hole: if you **force-quit** the iOS app, iOS disables restoration. Documented as a user rule, not fixed in code.

### 1.3 Watch background model

* `TetherService` is a foreground service of type **`connectedDevice`** (plus `health` if passive monitoring needs it on
  the installed Wear OS version). It has an **Ongoing Activity** (`androidx.wear:wear-ongoing`) so it shows on the watch
  face and is less likely to be killed.
* It owns the advertiser, GATT server, ANCS/AMS/CTS clients and the sync engine.
* It restarts on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`.
* Health data comes from a `PassiveListenerService` (Health Services), which runs without the FGS and writes to Room.
* One-time ADB setup (a script in `tools/watch-setup.sh`):
  * `dumpsys deviceidle whitelist +<pkg>`
  * `appops set <pkg> USE_FULL_SCREEN_INTENT allow` (for the call screen)
  * permission grants for faster iteration

### 1.4 Always-connected strategy (personal use)

Tether is for one owner on one watch + one phone, so every ADB-level privilege and Bluetooth setting is fair game.
Play-policy limits don't apply.

* **Both sides reconnect** (changed 2026-12-01 after Phase 0). While the link is down the watch advertises for the iOS
  app **and** keeps a background LE connect (`connectGatt(autoConnect = true)`) pending to the bonded iPhone. Whichever
  side connects first, the same ANCS client runs on that link. iOS sometimes reconnects by itself (BT toggle, back in
  range) and sometimes doesn't (after a watch reboot), so both paths are needed. After the first pairing the link does
  not depend on the iOS app at all: ANCS/AMS/CTS work even when the app is killed or its 7-day signature has expired.
* **Watch**
  * The link lives in the `TetherService` FGS. On disconnect it immediately restarts advertising and re-arms the
    background connect; a watchdog re-checks both every 60 s. The service also restarts on boot and on app update.
  * Target device: the iPhone address saved on the last bonded link, else the bonded device with Apple's iAP2 SDP
    record (`00000000-deca-fade-deca-deafdecacafe`).
  * Android 16 quirks to handle (Phase 0):
    * If the iPhone connects first while the background connect is pending, the pending client never gets its
      connect callback. On link up from the server side, replace it with a direct connect.
    * The cached GATT table of the iPhone can go stale (status 1, invalid handle on every op). Refresh the cache and
      discover again, once per connection.
    * No ATT over BR/EDR on this watch, so GATT can't ride the Classic link iOS opens on its own.
    * Pairing is started by the iPhone only (the watch's own `createBond()` raced it and lost the LE keys); the watch
      falls back to `createBond()` after 15 s of nothing.
  * `tools/watch-setup.sh` makes the app exempt from Doze and App Standby:
    * deviceidle whitelist
    * `RUN_ANY_IN_BACKGROUND` allow
    * standby bucket `active`
    * full-screen-intent appop
    * all runtime permissions pre-granted
  * Advertising: low-latency while unbonded or for 30 s after a disconnect, balanced (~250 ms) after that.
    Advertising stops while connected.
* **iPhone**
  * CoreBluetooth state restoration + a pending `connect()` after every disconnect + `retrievePeripherals(withIdentifiers:)`
    by the saved identifier, so there's no scanning after the first pairing. Needed for the first pairing and for
    app-level features (fitness sync); not needed to keep ANCS/AMS/CTS flowing.
  * ANCS/AMS/CTS are served by iOS, so notifications don't need the app awake.
  * Rule: **never force-quit Tether on iOS** (that disables restoration).
* **Link tuning (M2+):** request high connection priority only during sync batches and incoming calls.
  Otherwise use balanced, to save watch battery.
* **Pairing without the iOS app** *(verified 2026-12-01)*: open the watch's Settings → Connections →
  Bluetooth (makes it discoverable over Classic) → on the iPhone, Settings → Bluetooth → *Other Devices* → tap the
  watch → confirm the code on both. iOS pairs over Classic and derives the LE keys (CTKD), so the bond is `DUAL` with
  `le_linkkey_known` and persistent. iOS then opens the LE link by itself and ANCS starts (pair 21:14 → ANCS +4 s;
  BT toggle afterwards → ANCS +1.5 s). The same steps re-pair after a bond loss: first *Forget This Device* on the
  iPhone, then unpair the iPhone on the watch (never the Wear OS companion phone).
  * Not working: pairing through nRF Connect (path 2a). nRF Connect connected, but no read of the encrypted Info
    characteristic reached the watch, and iOS refused the watch's own pairing request (`PAIRING_FAILED` within 75 ms).
    The watch must not try to start pairing on an LE link; see the M2 note.
* **Measured (Phase 0, `docs/progress/phase0.md`):** BT toggle → ANCS back in 0.8 s; watch reboot → ANCS 1 s after the
  service starts (~2 min 20 s after reboot, boot-bound); unattended OTA → 3.3 s after the service starts; out of range
  and back → ANCS 2.4 s after the link returns. All with the iOS app expired. The M2 24 h soak checks stability.

---

## 2. Module structure

The template has Compose in `shared/` and a phone `androidApp/`. Both change:

```
Treaty/
├── settings.gradle.kts            include(":shared", ":wearApp", ":iosKit")
├── gradle/libs.versions.toml      versions from §3
├── shared/        KMP: android + iosArm64 + iosSimulatorArm64     (NO Compose)
│   └── commonMain/
│       ├── ble/            ByteReader/ByteWriter (LE), UUID constants
│       ├── ancs/           NotificationSource/ControlPoint/DataSource codecs, DataSource reassembler
│       ├── ams/            RemoteCommand, EntityUpdate codecs
│       ├── cts/            CurrentTime / LocalTimeInfo codecs
│       ├── proto/          Tether fitness protocol (§4): frames, opcodes, CRC32
│       ├── model/          Notification, CallState, MediaState, HrSample, StepInterval
│       ├── sync/           SyncSender (watch), SyncReceiver (phone) state machines, pure + testable
│       └── storage/        Room KMP: database, DAOs, entities (records, cursor, outbox)
│   └── commonTest/         golden-byte tests for every codec + sync state machine tests
├── wearApp/       Android application (replaces androidApp/), minSdk 30
│   ├── ui/                 Compose for Wear OS (M3): status, notification list, media, health
│   ├── service/            TetherService (FGS), BootReceiver, OngoingActivity
│   ├── ble/                Advertiser, TetherGattServer, GattClient (op queue), AncsClient, AmsClient, CtsClient
│   ├── notify/             NotificationPresenter, CallActivity (full-screen), action receivers
│   └── health/             PassiveListenerService, capability check, boot-time→Instant conversion
├── iosKit/        KMP iOS-only module → framework "TetherKit" (Compose Multiplatform UI + CoreBluetooth)   [added in M6]
│   └── iosMain/
│       ├── ui/             CMP screens: pairing, status, sync log, settings
│       ├── ble/            TetherCentral (CBCentralManager + restoration), peripheral delegate, op queue
│       └── health/         HealthWriter interface (implemented in Swift)
└── iosApp/        Xcode project (Swift shell). Until M6 it keeps the Phase 0 spike as a re-pair fallback   [rebuilt in M6]
    ├── iOSApp.swift        AppDelegate adaptor → TetherKit.start(), hosts ComposeUIViewController
    └── Health/HealthKitWriter.swift   thin wrapper: authorization, HKQuantitySample save, sync identifiers
```

Why `iosKit` is its own module: you asked for `shared/` to hold only protocol/models/sync/storage. iOS UI and
CoreBluetooth need a Kotlin home that produces the Xcode framework. The alternative is folding them into
`shared/iosMain`, which is fewer modules but mixes UI with logic. **I recommend `iosKit`.**

Interop split:
* **CoreBluetooth in Kotlin.** `platform.CoreBluetooth` bindings are adequate: delegates are `NSObject` subclasses
  implementing `CBCentralManagerDelegateProtocol`.
* **HealthKit in Swift.** Swift async APIs, `HKQuantity` units and metadata dictionaries are painful from K/N.
  Kotlin defines a callback-style interface, e.g. `fun save(batch: HealthBatch, done: (Boolean, String?) -> Unit)`,
  and the Swift class implements it and gets injected at startup.

---

## 3. Dependency versions (latest *stable*, checked 2026-11-23)

Checked against `maven-metadata.xml` on Maven Central / Google Maven and `services.gradle.org`,
excluding alpha/beta/rc/dev.

| Component | Coordinate | Template | Plan |
|---|---|---|---|
| Gradle | wrapper | 9.5.1 | **9.9.2** |
| Android Gradle Plugin | `com.android.tools.build:gradle` | 9.1.1 | **9.5.2** |
| Kotlin | `org.jetbrains.kotlin:*` | 2.4.21 | **2.4.21** |
| KSP (Room) | `com.google.devtools.ksp` | – | **2.3.14** |
| Compose Multiplatform | `org.jetbrains.compose` | 1.12.2 | **1.12.2** |
| CMP Material3 | `org.jetbrains.compose.material3:material3` | 1.12.0-alpha03 | **1.9.0** stable ⚠ see note |
| Lifecycle (CMP) | `org.jetbrains.androidx.lifecycle:*` | 2.11.0 | **2.11.0** |
| Wear Compose | `androidx.wear.compose:compose-material3`, `compose-foundation` | – | **1.7.2** |
| Wear Ongoing | `androidx.wear:wear-ongoing` | – | **1.1.0** |
| Health Services | `androidx.health:health-services-client` | – | **1.1.0** |
| AndroidX core | `androidx.core:core-ktx` | 1.19.1 | **1.19.1** |
| Activity Compose | `androidx.activity:activity-compose` | 1.13.0 | **1.13.0** |
| Lifecycle service | `androidx.lifecycle:lifecycle-service` | – | **2.11.1** |
| Room (KMP) | `androidx.room:room-runtime` / compiler | – | **2.8.5** |
| SQLite bundled | `androidx.sqlite:sqlite-bundled` | – | **2.7.1** |
| Coroutines | `org.jetbrains.kotlinx:kotlinx-coroutines-core` | – | **1.11.0** |
| Datetime | `org.jetbrains.kotlinx:kotlinx-datetime` | – | **0.8.0** |
| Logging | `co.touchlab:kermit` | – | **2.2.0** |
| Test | `app.cash.turbine:turbine` | – | **1.2.1** |

Notes:
* ⚠ **CMP Material3:** the last stable JetBrains `material3` is 1.9.0, while the template pins `1.12.0-alpha03`
  (newest pre-release is 1.13.0-rc01). In M1 I'll check whether 1.9.0 links against CMP 1.12.2. If it doesn't, we
  keep the template's alpha. That would be the only non-stable dependency, and it's iOS UI only.
* compileSdk/targetSdk stay at the template's **37**. wearApp gets **minSdk 30** (Wear OS 3).
* No BLE library: Kable/Nordic don't cover an Android GATT *server* plus iOS state restoration the way we need,
  and the surface is small. Raw `android.bluetooth` + CoreBluetooth behind a hand-written op queue.
* kotlinx-serialization is not needed (binary protocol is hand-rolled), so it's left out.
* Xcode: you need the Xcode version that supports **iOS 27 beta** device deployment, which is likely an Xcode beta.
  See risk R7.

---

## 4. Custom GATT service: Tether Fitness Sync

Base UUID: `7b37xxxx-ef2c-4062-9356-81a06ec80dc8` (randomly generated). All multi-byte integers are **little-endian**
(Bluetooth convention). All characteristics need an **encrypted (bonded) link**.

| UUID (`xxxx`) | Name | Properties | Purpose |
|---|---|---|---|
| `0001` | **Tether Service** | primary | advertised |
| `0002` | Info | Read | protocol version, capabilities, watch id |
| `0003` | Control Point | Write (with response) + Indicate | phone→watch commands, watch→phone responses |
| `0004` | Data | Notify | watch→phone record stream |
| `0005` | Status | Read + Notify | pending record count, newest seq. Lets the phone decide to sync. |

### 4.1 Info (read, 16 bytes)
```
u8  protoVersion = 1
u8  minCompatVersion = 1
u16 capabilities   bit0 HR, bit1 Steps, bit2 HR-exercise (future)
u64 watchId        random, generated on first launch (stable sync-identifier namespace)
u32 watchClockMs   low 32 bits of epoch ms at read time (drift estimate vs iPhone)
```

### 4.2 Control Point (phone → watch, write with response)
| Op | Name | Payload |
|---|---|---|
| `0x01` | HELLO | `u8 protoVersion, u16 maxPayload` (= negotiated MTU − 3 seen by iOS) |
| `0x02` | SYNC_REQUEST | `u64 afterSeq` (last seq the phone has durably stored, 0 = all) `u16 maxRecords` |
| `0x03` | ACK | `u64 upToSeq` (watch may prune ≤ upToSeq after its retention window) |
| `0x04` | ABORT | – |

Indications (watch → phone) on the same characteristic:
| Op | Name | Payload |
|---|---|---|
| `0x81` | HELLO_RSP | `u8 status, u8 protoVersion` |
| `0x82` | BATCH_BEGIN | `u16 batchId, u64 firstSeq, u16 recordCount, u16 frameCount` |
| `0x83` | BATCH_END | `u16 batchId, u64 lastSeq, u32 crc32` (CRC over concatenated frame payloads) |
| `0x84` | NOTHING_PENDING | `u64 newestSeq` |
| `0x8F` | ERROR | `u8 code` (1 bad version, 2 bad state, 3 storage error) |

Indications are acknowledged at the ATT layer, so control messages can't be lost silently. Data uses
notifications for throughput, and integrity comes from frame count + CRC.

### 4.3 Data frames (notify, ≤ maxPayload bytes)
```
u16 batchId
u16 frameIndex
u32 baseTime        epoch seconds; all record times in this frame are offsets from it
u8  recordCount
records...          packed, type-tagged
```
Record types:
```
0x01 HR       u8 type, u16 dt (s from baseTime), u8 bpm, u8 accuracy                = 5 bytes
              (u8 bpm covers 0–255; accuracy = Health Services HrAccuracy enum)
0x02 STEPS    u8 type, u16 dtStart, u16 durationS, u16 count                        = 7 bytes
```
Sequence numbers aren't repeated per record. Record *i* in a batch has `seq = firstSeq + i` across frames in order.
If a gap would exceed `u16` seconds, the watch starts a new frame with a new `baseTime`.

At MTU 185 (typical iOS) that's about 35 HR records per frame. A full 24 h with 1 Hz exercise HR is
~86 k records ≈ 430 KB worst case, a few minutes at realistic BLE throughput. Normal days are far smaller.

### 4.4 Sync flow
1. Connect → phone reads Info, writes HELLO → HELLO_RSP.
2. Phone subscribes to Status. When `newestSeq > phoneCursor`, the phone writes `SYNC_REQUEST(afterSeq=cursor, max=2000)`.
3. Watch: BATCH_BEGIN → N Data frames (each sent only after `onNotificationSent`) → BATCH_END.
4. Phone checks the frame count and CRC, then writes records to **its local Room outbox** (file protection
   `completeUntilFirstUserAuthentication`) and advances the cursor in the same transaction. Then it sends **ACK**.
   It repeats until NOTHING_PENDING.
5. Separately, the phone's **HealthKit flusher** drains the outbox into HealthKit when protected data is available
   (device unlocked). Each sample gets:
   * `HKMetadataKeySyncIdentifier = "tether:<watchId>:<seq>"`
   * `HKMetadataKeySyncVersion = 1`
   * `HKDevice(name: "Galaxy Watch4", manufacturer: "Samsung")`

   Retries are idempotent: HealthKit replaces on matching sync identifier.
6. A bad CRC, missing frame or disconnect mid-batch means no ACK. The phone re-requests from the same cursor.
   The watch keeps acked records for 7 days, then prunes.

Mapping: HR → `HKQuantitySample(.heartRate, count/min, start=end=t)`. Steps → `HKQuantitySample(.stepCount,
start, end)`. The Health app's source priority prevents double-counting with iPhone steps in daily totals.

---

## 5. Phase 0 — spike: one ANCS notification in the watch's logcat

Goal: prove the core assumption (a third-party Wear OS app on a standalone Galaxy Watch 4 can bond with an iPhone
and consume ANCS) **before** building anything else. Throwaway code in `wearApp/` (package `…spike`) plus an optional Swift spike in `iosApp/iosApp/Spike/`.

Steps:
1. **Watch facts.** Connect ADB over Wi-Fi and record:
   * `getprop ro.build.version.release`, `ro.build.version.sdk`, `ro.build.display.id` (which Wear OS / One UI Watch
     version decides the permission model: `BODY_SENSORS` vs `android.permission.health.*`)
   * `dumpsys bluetooth_manager` (bond list, LE advertising support)
2. **Watch spike app** (~200 lines):
   * Request `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`.
   * Open a GATT server with the Tether service (one encrypted-read char).
   * Advertise the Tether UUID + ANCS solicitation (connectable, `ADVERTISE_MODE_LOW_LATENCY`).
   * On incoming connection: `connectGatt` back → `discoverServices` → find ANCS.
   * Enable CCCD on **Data Source**, then **Notification Source** (this triggers pairing if not yet bonded).
   * On each Notification Source event, log the 8 bytes decoded, write `GetNotificationAttributes(uid, AppId, Title(64), Message(128))`,
     reassemble Data Source, and log it.
   * Log tag `TetherSpike`.
3. **iPhone side:** try the cheapest option first.
   * **3a.** A generic BLE app (nRF Connect / LightBlue) connects to the watch and reads the encrypted char to pair.
     Check whether iOS 27 grants ANCS to a bond made this way.
   * **3b.** If not, use a ~60-line Swift app: `scanForPeripherals([tetherUUID])` → `connect(p, options:[RequiresANCS: true])`.
     This also proves free-Personal-Team signing works on the iOS 27 beta, and that the **HealthKit** and
     **Background Modes** capabilities can be added to a Personal Team target.
4. Send yourself a WhatsApp/iMessage.

**Done when:** `adb logcat -s TetherSpike` shows something like
`ANCS ADDED uid=… cat=Social flags=… app=net.whatsapp.WhatsApp title="…" msg="…"`
for a live notification, and the bond survives a watch reboot. **Go/no-go gate.** If ANCS can't be reached from a
third-party app on this watch, we stop and re-plan before M1.

Also capture in the spike notes: negotiated MTU, whether AMS/CTS appear in discovery, and the pairing UX on both devices.

---

## 6. Milestones

Each milestone ends with a short demo + notes in `docs/progress/Mx.md`.

### M1 — Scaffold & codecs
* Move `androidApp` → `wearApp` (Wear manifest, `uses-feature android.hardware.type.watch`, standalone meta-data).
* Strip Compose from `shared`. Bump versions per §3. `shared` keeps its iOS targets (so M6 can reuse the codecs and
  sync code), but nothing iOS is built or checked until M6. `iosKit` and the Xcode wiring move to M6.
* Pure-Kotlin codecs for ANCS, AMS, CTS and the Tether protocol, plus the DataSource reassembler.
* **Done:** `./gradlew :shared:allTests :wearApp:assembleDebug` is green on Linux.
  * Codec tests use golden byte vectors from Apple's ANCS/AMS specs, including fragmented Data Source responses and error codes `0xA0–0xA3`.

### M2 — Robust link (no features yet)
* Watch: `TetherService` FGS + Ongoing Activity, advertiser, GATT server, serialized GATT client op queue,
  bond management, boot restart, ADB setup script.
* Both-sides reconnect per §1.4: advertising + background LE connect, with the Android 16 workarounds.
  Connection status on the watch (Ongoing Activity + complication). No iOS app.
* Pairing and re-pairing from iPhone Settings (§1.4), written up as a short how-to in `docs/`.
* Drop the watch's `createBond()` fallback: iOS refuses watch-initiated LE pairing, and it raced the iPhone's own
  pairing in Phase 0.
* **Done:**
  * First pairing done from iPhone Settings only (no Tether iOS app installed), and ANCS works.
  * Link re-establishes within **30 s** after: walking out of range and back, watch reboot, BT toggle on either side,
    and iPhone reboot. No iOS app installed or running.
  * **24 h soak** with no manual intervention. Watch battery impact noted from `dumpsys batterystats`.
* Added 2026-12-02/10 (user): basic system notifications (from M3) and calls on Samsung's call screen through the
  Bluetooth hands-free link, with Tether's own call screen as fallback and Tether-written call history (from M4).
  Results: `docs/progress/M2.md`. The soak and battery measurement were deferred by the user.

### M3 — Notifications (feature 1)
* Full ANCS client:
  * Added / Modified / Removed handling
  * PreExisting flag (sync current notifications on connect, capped at 20)
  * Silent / Important flags mapped to channels
  * App display name via `GetAppAttributes` (cached in Room)
* Watch notifications get a **Dismiss** action plus swipe-to-dismiss `deleteIntent` → `PerformNotificationAction(uid, Negative)`.
  iPhone-side removal → cancel on the watch.
* **Done:**
  * 50 consecutive test notifications from ≥ 3 apps all appear, with p95 latency **< 3 s** from iPhone banner.
  * Dismiss on the watch removes the notification from the iPhone, and clearing on the iPhone removes it from the watch.
  * Emoji/Devanagari text renders correctly (UTF-8 across fragments).
  * No duplicates after reconnect.

### M4 — Calls (feature 2)
* `IncomingCall` category → full-screen `CallActivity` (caller title, Accept = Positive, Reject = Negative) with
  vibration pattern. `MissedCall` → normal notification. Removed event → close screen.
* **Done:**
  * Accept and reject both work for regular calls and WhatsApp calls, across 10 calls each.
  * The screen appears with the watch screen off/locked.
  * The call screen closes within 2 s when the caller hangs up or the call is answered on the iPhone.

### M5 — Media (AMS) + time (CTS) (feature 3)
* AMS:
  * Subscribe to Player (name, playback info, volume) and Track (artist, title, duration)
  * Truncated-value fallback via the Entity Attribute read
  * Wear media screen with play/pause, next/prev, vol±; buttons disabled when not in the supported-commands list
* CTS: read + subscribe Current Time & Local Time Info, compute watch-vs-iPhone drift and timezone mismatch.
  A third-party app **cannot set the system clock** (see R5), so Tether shows a status warning and offers the documented fix.
* **Done:**
  * Spotify and Apple Music: track title appears within 2 s of a change, and all five controls work.
  * Drift and timezone mismatch are shown correctly after you deliberately set the watch clock wrong.

### M6 — iOS app + fitness sync (feature 4)
* **Prerequisite:** confirm the Personal Team allows the HealthKit and Background Modes capabilities (Phase 0 left this open).
* iOS app scaffolding (moved from M1/M2): add `iosKit`, point the Xcode build phase at
  `:iosKit:embedAndSignAppleFrameworkForXcode`, CMP screens (status, sync log, settings).
  `TetherCentral` with restoration and pending-connect reconnect, used for the custom fitness service only.
  ANCS/AMS/CTS stay on the watch's side of the link, so the app joins the existing link and never owns it.
* Watch: capability check, then `PassiveMonitoringClient` for `HEART_RATE_BPM` + `STEPS`.
  Boot-relative timestamps are converted to `Instant`. Records go into Room with a monotonic seq.
  Sync sender per §4.
* iOS: sync receiver, outbox, Swift `HealthKitWriter` (authorization for heartRate + stepCount write),
  flush on `protectedDataDidBecomeAvailable` and on every background wake.
* **Done:**
  * After 24 h, HealthKit's Tether-source step total is within **±2 %** of the watch's own daily step count,
    and HR samples appear in Health with correct timestamps/timezone.
  * Killing the link mid-batch 10 times produces **zero duplicates and zero gaps** (seq audit view on the iPhone).
  * Locked-phone sync queues and flushes on unlock.
  * Notifications, calls and media keep working with the iOS app killed or expired (no regression from M2–M5).

### M7 — Hardening
* Battery tuning (advertising intervals once bonded, connection parameters, batching thresholds).
* Error UI, log export on both sides, 7-day re-sign checklist.
* **Done:** a **72 h** real-life run with all four features. Watch lasts a full day (≥ 16 h) with Tether running.
  No crash in either app.

---

## 7. Top risks & mitigations

| # | Risk | Likelihood / impact | Mitigation |
|---|---|---|---|
| R1 | **ANCS not reachable**. Samsung's BT stack or iOS 27 policy blocks a third-party Android app from bonding and consuming ANCS. | Med / fatal | Phase 0 is a hard go/no-go gate before any other work. Try both pairing paths (generic app vs `RequiresANCS`). Watch-side variants to try: `createBond()` first, then client connect vs. waiting for SMP. |
| R2 | **Watch kills the service** (Doze, Samsung battery manager, Wear OS FGS limits) → advertising stops → no reconnect. | High / high | FGS `connectedDevice` + Ongoing Activity. Deviceidle whitelist via ADB. Boot receiver. A watchdog restarts advertising. M2 24 h soak measures it. |
| R3 | **iOS doesn't relaunch / reconnect** after suspension or a beta regression. | Med / high | Restoration + pending connect. Since ANCS is system-served, notifications only need the *link*, not the app. Never force-quit (documented). Log restoration events to the sync log. |
| R4 | **Passive HR on Galaxy Watch 4 via Health Services is sparse or unsupported** (Samsung samples on its own schedule). | Med / med | Capability check at startup. Accept whatever sample density the platform gives (it's raw data either way). Optional later: exercise-mode HR via `ExerciseClient`. Samsung Health Sensor SDK is a fallback but needs partner approval, so not planned. |
| R5 | **CTS "time sync" can't set the watch clock**. `SET_TIME` / `SET_TIME_ZONE` are privileged and can't be granted via `pm grant`. | High (certain) / low | Redefine the feature as drift + timezone detection and a warning. Keep the watch on auto time via Wi-Fi NTP. During M5, investigate (no promises) whether a shell-level command (`cmd time_detector …` / `cmd alarm …`) helps from the ADB script. |
| R5a | *(found in Phase 0)* **Standalone watch has no time source at all**: it was at 2024-11-04 on 2026-11-23. No NTP, no companion. | Certain / high | Correct it from the ADB host with `cmd time_detector suggest_network_time` (a `tools/watch-time-sync.sh`, run whenever ADB is connected). The watch app tracks the iPhone-vs-watch offset from CTS on every connect and uses it to correct its own timestamps (health samples, logs), so data stays right even when the clock drifts. |
| R6 | **Free Apple ID**: 7-day expiry, capability limits (HealthKit / Background Modes need confirming). | Certain / med | Confirm capabilities in Phase 0 step 3b. Weekly re-sign calendar reminder. An expired app keeps the bond, and ANCS keeps working because it's system-side and the watch reconnects by itself (§1.4, verified in Phase 0), so only fitness sync pauses. Upgrade path: a paid account if limits bite. |
| R7 | **iOS 27 beta + Xcode beta + Kotlin/Native** compatibility (K/N supports specific Xcode versions). CoreBluetooth beta bugs. | Med / med | Build the framework with whatever Xcode K/N supports and deploy with the beta Xcode if needed, with `kotlin.apple.xcodeCompatibility.nowarn=true`. Pin known-good beta builds in notes. Re-run the Phase 0 spike after each iOS beta update. |
| R8 | **GATT client + server on one link** on Android: op-queue races, `status 133`, duplicate connections, `onNotificationSent` flow control. | High / med | Single serialized op queue with timeouts. Never more than one outstanding GATT op. Refresh/rebond paths. Unit-testable state machine in `shared`. |
| R9 | **HealthKit writes fail while the iPhone is locked** (protected data) during background BLE wakes. | Certain / med | ACK on local durable outbox, not on HealthKit. Flush on unlock. Idempotent sync identifiers. |
| R10 | **Notification storms / large attributes** (group chats) → slow Data Source, BLE congestion. | Med / low | Cap Title 64 / Message 256 bytes. Fetch attributes lazily for Silent+PreExisting. Coalesce Modified events per uid. |
| R11 | **Bond / identity loss**: iOS beta update, "Forget this device", or watch BT reset drops the bond or changes the identity address → silent disconnection. | Med / high | Watch detects auth failures and re-enters pairing mode (low-latency advertising). The iOS app falls back to scanning when `retrievePeripherals` returns nothing. A one-tap "re-pair" flow on both sides. Phase 0 notes the exact re-pair steps. *(2026-12-01: until M6, re-pair from iPhone Settings per §1.4; the watch side stays as described.)* |
| R12 | **iOS stops serving the link without an app**: a future iOS update could stop accepting the watch's own reconnect, or limit ANCS to apps that connect. | Low / high | Detect it: the M2 checks run with no iOS app, and are re-run after each iOS update. Fallback: the Phase 0 spike in `iosApp/` already keeps the link with restoration + pending connect; bring `TetherCentral` forward from M6. |

---

## 8. Working conventions

* Everything protocol-level is pure Kotlin in `shared/commonMain` with byte-level tests. Platform code only moves bytes.
* Log tags: `Tether/<Component>`. One `adb logcat -s 'Tether*'` shows the whole watch story.
* Watch builds and deploys from Linux (`./gradlew :wearApp:installDebug` over ADB Wi-Fi). iOS builds on the Mac.
* After approval, I'll start with **Phase 0 only**, then stop and report results before M1.

## 9. Decisions log
* 2026-12-10: iPhone calls go through Bluetooth hands-free (watch = hands-free unit, iPhone = audio gateway) so Samsung's
  call screen and audio work for incoming and outgoing calls. iOS doesn't reconnect hands-free, so an adb-started
  helper (`tools/watch-calls-helper.sh`) keeps it up until the next watch reboot; a self-restarting variant was put off.
  M4's own call screen stays as the fallback when hands-free is down. Cover-to-mute stays watch-only.
* 2026-12-10: battery and performance (24 h soak) deferred to later, by the user.
* 2026-11-23: plan approved. `iosKit` module: yes. CTS: drift/timezone detection only.
* Package/bundle id (decided 2026-12-01, M1): **`app.tether.*`**. `shared` → `app.tether.shared` (code under
  `app.tether.{ble,ancs,ams,cts,proto}`), watch app id and code → `app.tether.wear`. The iOS bundle id becomes
  `app.tether.ios` (+ team suffix if the free team needs one) when the iOS app is rebuilt in M6; until then the
  Phase 0 spike keeps `com.example.treaty.tether`.
* 2026-12-01: Phase 0 verdict **GO** (`docs/progress/phase0.md`). §1.4 changed: both sides reconnect; the watch keeps a
  background LE connect to the bonded iPhone, so the link no longer depends on the iOS app after the first pairing.
* 2026-12-01 (approved): the iOS app is needed only for fitness sync. M1–M5 are watch-only; the
  iOS app (`iosKit`, `TetherCentral`, HealthKit) is built in M6. First pairing and re-pairing are done from iPhone Settings.
