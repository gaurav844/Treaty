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
![Status](https://img.shields.io/badge/status-Phase_0_spike-FF8A5C)

</div>

---

## Why

Galaxy Watches officially pair only with Android phones, and Apple's own fix (iOS Notification Forwarding)
is limited to the EU. Every iPhone, however, already exposes **ANCS / AMS / CTS** to bonded Bluetooth LE accessories,
the same interfaces dedicated fitness bands use. Tether makes the watch behave like such an accessory and builds
the rest on top.

| # | Feature | Protocol | Status |
|---|---|---|---|
| 1 | iPhone notifications on the watch, with dismiss | ANCS | 🧪 client built; waiting on the LE pairing test |
| 2 | Accept / reject calls | ANCS actions | 📋 planned (M4) |
| 3 | Media controls + time sync | AMS + CTS | 📋 planned (M5); CTS probe built |
| 4 | Steps & heart rate → HealthKit | Custom GATT service | 📋 planned (M6); protocol designed |

Out of scope: message replies, SMS, call audio.

## Architecture

One Bluetooth LE link carries four roles: the watch is both a **GATT server** (Tether's own service) and a
**GATT client** (Apple's services, hosted by iOS).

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

- **Always connected.** The watch keeps advertising whenever it's unlinked: immediately on disconnect, again from a
  60 s watchdog, and on boot or Bluetooth restart. ADB-level Doze/standby exemptions keep it alive.
  On iOS, state restoration plus a pending/auto reconnect means the link comes back without user action.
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
| Watch | Wear OS (Android 14 on the test device), `android.bluetooth` GATT server + client, foreground service, Health Services |
| iPhone | Compose Multiplatform UI (`iosKit`), CoreBluetooth with state restoration, HealthKit via thin Swift wrappers |
| Build | Gradle 9 / AGP 9 version catalog; Xcode project embedding the KMP framework |
| Tooling | Bash + ADB scripts for device setup, Pillow-based icon generator |

Dependency versions were checked against Maven Central / Google Maven at planning time. See [docs/PLAN.md §3](docs/PLAN.md#3-dependency-versions-latest-stable-checked-2026-11-23).

## Repository layout

```
├── wearApp/            Wear OS app (Phase 0: ANCS spike: GATT server, advertiser, ANCS client, FGS)
├── shared/             KMP module: protocol, models, sync, storage (filled in M1)
├── iosApp/             Xcode project; Spike/ holds the CoreBluetooth pairing & reconnect test app
├── tools/
│   ├── watch-setup.sh      install + always-connected hardening over ADB
│   ├── watch-facts.sh      record OS / Bluetooth facts of the watch
│   ├── watch-time-sync.sh  set the watch clock from this computer
│   └── icon/               single-source icon & splash generator
└── docs/
    ├── PLAN.md             full plan: architecture, packet design, milestones, risks
    └── progress/           per-phase runbooks and findings
```

## Getting started

### Watch (Linux / macOS / Windows)

```bash
# Watch: Settings → Developer options → Wireless debugging → Pair new device
adb pair <ip>:<pair-port> && adb connect <ip>:<port>

tools/watch-setup.sh          # build, install, grant permissions, Doze-exempt, launch
tools/watch-time-sync.sh      # fix the watch clock (standalone watches have no time source)
adb logcat -s TetherSpike     # watch the link come up
```

### iPhone (macOS + Xcode)

1. Install Android Studio (JDK + Android SDK; Gradle builds the KMP framework) and an Xcode that supports your iOS version.
2. Open `iosApp/iosApp.xcodeproj` → Signing & Capabilities → choose your team (a free Personal Team works; builds expire after 7 days).
3. Turn on Developer Mode on the iPhone, then Run.
4. Accept pairing and allow notification sharing. The spike app logs ANCS authorisation and reconnect events.

A quicker check without Xcode: connect from **nRF Connect** on the iPhone and read characteristic `7B370002-…`
to trigger pairing. The full runbook is in [docs/progress/phase0.md](docs/progress/phase0.md).

## Roadmap

| Milestone | Scope | Done when |
|---|---|---|
| **Phase 0** | ANCS spike + always-connected groundwork | a live iPhone notification is decoded in watch logcat; the bond survives reboot |
| M1 | Scaffold & codecs | KMP modules, `iosKit`, codec tests green on Linux |
| M2 | Robust link | reconnect < 30 s after range loss, reboot or BT toggle; 24 h soak |
| M3 | Notifications | 50/50 delivered, p95 < 3 s, two-way dismiss |
| M4 | Calls | accept / reject from a full-screen watch UI |
| M5 | Media + time | AMS controls; CTS drift detection |
| M6 | Fitness sync | 24 h steps within ±2 %; zero duplicates or gaps across 10 interrupted syncs |
| M7 | Hardening | 72 h real-life run; full-day battery |

The risk register (ANCS access, background limits, beta OS quirks, bond loss and more) is in [docs/PLAN.md §7](docs/PLAN.md#7-top-risks--mitigations).

## Current status

Phase 0 is **in progress**.

- ✅ The watch app builds, runs on a Galaxy Watch4 (SM-R870, Android 14), registers its GATT service and advertises.
  It restarts after updates and reboots.
- ✅ 10/10 codec unit tests pass.
- ✅ The watch clock was corrected over ADB (it had drifted to 2024).
- ⏳ **Next:** an LE pairing from the iPhone. The existing Classic Bluetooth link to the phone doesn't carry ANCS, so the
  iPhone has to open an LE connection to Tether's service.

## Disclaimer

A personal, non-commercial project. Not affiliated with Apple or Samsung. ANCS, AMS and CTS are used as documented by
Apple and the Bluetooth SIG for accessory developers.
