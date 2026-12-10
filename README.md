<div align="center">

<img src="iosApp/iosApp/Assets.xcassets/AppIcon.appiconset/app-icon-1024.png" width="128" alt="Tether app icon: a watch tethered to a phone" />

# Tether

**Galaxy Watch ⇄ iPhone, over standard Apple Bluetooth LE services.**

Tether connects a Wear OS watch to an iPhone without Apple's EU-only notification forwarding.
It speaks Apple's own accessory protocols (**ANCS**, **AMS**, **CTS**) and adds a custom GATT service for syncing fitness data into **HealthKit**.

![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin_Multiplatform-2.4.21-7F52FF?logo=kotlin&logoColor=white)
![Compose Multiplatform](https://img.shields.io/badge/Compose_Multiplatform-1.12.2-4285F4?logo=jetpackcompose&logoColor=white)
![Wear OS](https://img.shields.io/badge/Wear_OS-API_30%2B-34A853?logo=wearos&logoColor=white)
![iOS](https://img.shields.io/badge/iOS-CoreBluetooth_%2B_HealthKit-000000?logo=apple&logoColor=white)
![Status](https://img.shields.io/badge/status-M2_done-FF8A5C)

</div>

---

## Why

Galaxy Watches officially pair only with Android phones, and Apple's own fix (iOS Notification Forwarding)
is limited to the EU. Every iPhone, however, already exposes **ANCS / AMS / CTS** to bonded Bluetooth LE accessories,
the same interfaces dedicated fitness bands use. Tether makes the watch behave like such an accessory and builds
the rest on top.

| # | Feature | Protocol | Status |
|---|---|---|---|
| 1 | iPhone notifications on the watch, with dismiss | ANCS | ✅ shown as Wear OS notifications (M2); dismiss → iPhone in M3 |
| 2 | Calls: Samsung's call screen, audio on the watch, call history | Bluetooth hands-free (HFP) + ANCS | ✅ working (M2); fallback screen with ANCS answer/decline |
| 3 | Media controls + time sync | AMS + CTS | 📋 planned (M5); codecs built, CTS read on every link |
| 4 | Steps & heart rate → HealthKit | Custom GATT service | 📋 planned (M6); protocol codecs built |

Out of scope: message replies, SMS.

## Architecture

One Bluetooth LE link carries four roles: the watch is both a **GATT server** (Tether's own service) and a
**GATT client** (Apple's services, hosted by iOS). Notifications, calls, media and time need **no iPhone app**:
iOS serves ANCS/AMS/CTS itself and the watch keeps the link up. The iOS app only arrives in M6, for HealthKit.

```mermaid
flowchart LR
    subgraph iPhone["iPhone (iOS)"]
        A["Tether iOS app<br/>CoreBluetooth central<br/>+ state restoration"]
        S["iOS system<br/>ANCS · AMS · CTS<br/>(GATT server)"]
        H[(HealthKit)]
    end
    subgraph Watch["Galaxy Watch (Wear OS)"]
        F["Foreground service<br/>advertiser + GATT server<br/>(Tether fitness service)"]
        C["ANCS / AMS / CTS client"]
        HS[Health Services]
    end
    A -- "connects, RequiresANCS" --> F
    A -- "fitness records" --> H
    F -- "sync frames" --> A
    C -- "subscribe / control point" --> S
    S -- "notifications, media, time" --> C
    HS --> F
```

**Design highlights**

- **Always connected, from both sides.** Whenever it's unlinked, the watch advertises *and* keeps a background LE
  connect pending to the bonded iPhone, so the link returns whether iOS or the watch reconnects first: 0.8 s after a
  Bluetooth toggle, about 1 s after the service starts on boot, seconds after walking back into range. ADB-level
  Doze/standby exemptions keep it alive.
- **Protocol code is pure Kotlin.** ANCS/AMS/CTS codecs and the sync protocol have no platform imports and are tested
  against golden byte vectors, including Data Source responses fragmented mid-UTF-8-codepoint.
- **Custom fitness sync service**:
  - packets are little-endian, framed and checked with CRC32
  - sequence-numbered records sync resumably from a cursor
  - the phone ACKs after a durable local write (HealthKit is locked while the phone is), then flushes to HealthKit
    with `HKMetadataKeySyncIdentifier`, so retries can never duplicate samples
  - see [§4 of the plan](docs/PLAN.md#4-custom-gatt-service-tether-fitness-sync)
- **Serialized GATT op queue.** Android allows one outstanding GATT operation per connection, so every op runs through
  a single-threaded queue with timeouts.
- **Clock correction.** A standalone watch has no time source of its own, and this one had drifted by two years.
  `tools/watch-time-sync.sh` corrects it through Android's `time_detector` from an NTP-synced host. Later milestones
  stamp health samples using the iPhone's CTS clock.

## Tech stack

| Layer | Choice |
|---|---|
| Shared logic | Kotlin Multiplatform 2.4.21: protocol codecs, models, sync engine, Room KMP storage |
| Watch | Wear OS (Android 16 on the test device), `android.bluetooth` GATT server + client, foreground service, Health Services |
| iPhone | Compose Multiplatform UI (`iosKit`), CoreBluetooth with state restoration, HealthKit via thin Swift wrappers |
| Build | Gradle 9.9 / AGP 9.5 version catalog; Xcode project embedding the KMP framework (M6) |
| Tooling | Bash + ADB scripts for device setup, Pillow-based icon generator |

Dependency versions were checked against Maven Central / Google Maven at planning time. See [docs/PLAN.md §3](docs/PLAN.md#3-dependency-versions-latest-stable-checked-2026-11-23).

## Repository layout

```
├── wearApp/            Wear OS app, app.tether.wear: link service, notifications, calls, status
├── shared/             KMP module, app.tether.*: ANCS / AMS / CTS / Tether protocol codecs (models, sync, storage later)
├── iosApp/             Xcode project; Spike/ holds the Phase 0 CoreBluetooth test app (real iOS app in M6)
├── tools/
│   ├── watch-setup.sh      install + always-connected hardening over ADB
│   ├── watch-facts.sh      record OS / Bluetooth facts of the watch
│   ├── watch-time-sync.sh  set the watch clock from this computer
│   ├── watch-reconnect-timer.sh  time the reconnect after walking out of range
│   ├── watch-calls-helper.sh  keep the hands-free link up (Samsung call screen for iPhone calls)
│   ├── hfp-keeper/         the helper's on-watch program
│   └── icon/               single-source icon & splash generator
└── docs/
    ├── PLAN.md             full plan: architecture, packet design, milestones, risks
    ├── pairing.md          pairing, re-pairing, call setup
    └── progress/           per-phase runbooks and findings
```

## Getting started

### Watch (Linux / macOS / Windows)

```bash
# Watch: Settings → Developer options → Wireless debugging → Pair new device
adb pair <ip>:<pair-port> && adb connect <ip>:<port>

tools/watch-setup.sh          # build, install, grant permissions, Doze-exempt, launch
tools/watch-time-sync.sh      # fix the watch clock (standalone watches have no time source)
tools/watch-calls-helper.sh start  # after each watch reboot: iPhone calls on Samsung's call screen
adb logcat -s Tether          # watch the link come up
```

### Pair the iPhone (no app needed)

1. Watch: Settings → Connections → Bluetooth (keep the screen open so the watch is discoverable).
2. iPhone: Settings → Bluetooth → *Other Devices* → tap the watch, confirm the code on both.
3. iPhone: Settings → Bluetooth → ⓘ next to the watch → turn on **Share System Notifications**.
4. iPhone, same list: tap the watch once to connect it as a hands-free device (calls on Samsung's call screen).

iOS opens the LE link itself and notifications start within seconds. Re-pairing and call setup: [docs/pairing.md](docs/pairing.md).

## Roadmap

| Milestone | Scope | Done when |
|---|---|---|
| Phase 0 ✅ | ANCS spike + always-connected groundwork | a live iPhone notification is decoded in watch logcat; the bond survives reboot |
| M1 ✅ | Scaffold & codecs | `app.tether` packages, codec tests green on Linux |
| M2 ✅ | Robust link (+ notifications, calls) | reconnect < 30 s after range loss, reboot, BT toggle, iPhone reboot, with no iOS app; 24 h soak |
| M3 | Notifications | 50/50 delivered, p95 < 3 s, two-way dismiss |
| M4 | Calls | accept / reject from a full-screen watch UI |
| M5 | Media + time | AMS controls; CTS drift detection |
| M6 | iOS app + fitness sync | 24 h steps within ±2 %; zero duplicates or gaps across 10 interrupted syncs |
| M7 | Hardening | 72 h real-life run; full-day battery |

The risk register (ANCS access, background limits, beta OS quirks, bond loss and more) is in [docs/PLAN.md §7](docs/PLAN.md#7-top-risks--mitigations).

## Current status

**Phase 0: GO** (2026-12-01), see [docs/progress/phase0.md](docs/progress/phase0.md). **M1 done**, see [docs/progress/M1.md](docs/progress/M1.md). **M2 done** (soak deferred), see [docs/progress/M2.md](docs/progress/M2.md).

- ✅ Live iPhone notifications decoded on a Galaxy Watch4 (SM-R870, Android 16) from iOS 27.3.
- ✅ The link survives watch reboots, unattended OS updates, Bluetooth toggles and walking out of range, with no iOS app.
- ✅ Pairing works from iPhone Settings alone.
- ✅ Shared ANCS / AMS / CTS / Tether-protocol codecs with 40 golden-byte tests.
- ✅ iPhone notifications as normal Wear OS notifications; iPhone calls (incoming and outgoing) on Samsung's call screen
  with audio on the watch and entries in the watch's call history.

## Disclaimer

A personal, non-commercial project. Not affiliated with Apple or Samsung. ANCS, AMS and CTS are used as documented by
Apple and the Bluetooth SIG for accessory developers.
