# Pairing the iPhone and setting up calls

No iOS app is needed. Everything is done from iPhone Settings plus one adb script on a computer.

## First pairing

1. Install Tether on the watch: `tools/watch-setup.sh` (wireless debugging must be on; see the README).
2. Watch: open Settings → Connections → Bluetooth and keep that screen open so the watch is discoverable.
3. iPhone: Settings → Bluetooth → *Other Devices* → tap the watch and confirm the code on both.
4. iPhone: Settings → Bluetooth → ⓘ next to the watch → turn on **Share System Notifications**.

Within a few seconds Tether's indicator (ongoing activity or complication) changes to **Linked**, and iPhone notifications
show on the watch as normal Wear OS notifications.

Indicator states:

| State | Meaning |
|---|---|
| Linked | iPhone connected, notifications flowing |
| Away | waiting for the iPhone (out of range or its Bluetooth off); reconnects by itself |
| Pair | no bonded iPhone: pair as above |
| Re-pair | the bond is broken (encryption fails): re-pair as below |
| BT off | the watch's Bluetooth is off |

While linked, the status line ends with "calls: tap watch in iPhone Bluetooth" if the hands-free link (below) is down.

## Calls on Samsung's call screen

With the watch also connected as a Bluetooth **hands-free** device, every iPhone call (incoming and outgoing) uses
Samsung's own call screen, with the call audio on the watch. Without hands-free, Tether shows its own incoming-call
screen instead (answer/decline on the iPhone, audio on the iPhone), and outgoing calls aren't shown.

iOS only connects hands-free when you tap the watch in iPhone Settings → Bluetooth, and neither side reconnects it after
a drop. The watch reconnects it at startup by itself. For every other drop, run the helper once after each watch reboot:

```bash
tools/watch-calls-helper.sh start    # keeps hands-free connected until the watch reboots
tools/watch-calls-helper.sh status   # running? hands-free connected?
tools/watch-calls-helper.sh log      # what it did
tools/watch-calls-helper.sh stop
```

The helper runs on the watch under adb's shell user, which may manage Bluetooth profiles (an app may not). It checks
every 3 s while hands-free is down, reconnects as soon as the iPhone is in range, and sets the watch's hands-free
connection policy for the iPhone to *allowed*. It keeps running after adb disconnects; a watch reboot ends it.

Tether records iPhone calls in the watch's call history (Samsung's Phone app → Recents), because Samsung doesn't log
hands-free calls. Only calls the watch sees while connected are recorded; the iPhone's own history can't be read.

## Re-pairing

1. iPhone: Settings → Bluetooth → ⓘ next to the watch → **Forget This Device**.
2. Watch: Settings → Connections → Bluetooth → unpair the iPhone. **Never unpair the Wear OS companion phone** (the
   Android phone the watch was set up with); that would force a factory reset.
3. Pair again as in *First pairing*, then tap the watch once in iPhone Settings → Bluetooth to connect hands-free, and
   run `tools/watch-calls-helper.sh start`.

## Notes

- The watch's own Bluetooth screen doesn't list the iPhone while it's connected; that's normal.
- *Device Type* in the iPhone's ⓘ menu doesn't change any of this (Car Stereo was tried, 2026-12-10).
- Covering the watch to mute a ringing call silences only the watch; the iPhone keeps ringing. The iPhone offers no way
  for an accessory to silence its ringer short of declining the call.
