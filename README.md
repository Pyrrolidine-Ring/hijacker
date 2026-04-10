# Hijacker

Hijacker is a graphical front-end for the penetration-testing tools **Aircrack-ng**, **Airodump-ng**, **MDK3**, and **Reaver**. It drives them without typing shell commands or copy-pasting MAC addresses.

**This repository** ([`Deathtanium/hijacker`](https://github.com/Deathtanium/hijacker)) is an **Android 15–oriented fork** of [chrisk44/Hijacker](https://github.com/chrisk44/Hijacker), with NetHunter chroot integration fixes, **explicit monitor-mode intent**, safer teardown around capture, and host-root execution paths suited to Magisk / KernelSU style roots.

The app targets **ARM** devices (**armv7** / **arm64**) with a Wi‑Fi interface that can be placed in **monitor mode** (custom firmware such as [Nexmon](https://github.com/seemoo-lab/nexmon) on supported BCM chipsets, or an external adapter + OTG). Required userland binaries ship in the APK.

**Root is required** (e.g. Magisk, KernelSU, SuperSU).

## Features

### Information gathering
- List access points and stations (including hidden APs)
- Isolate an AP and watch beacons / data / clients
- AP and station statistics
- OUI-based manufacturer lookup (bundled DB + optional user merge)
- Signal strength and filters
- Save captures to `.cap` / IVs / handshakes per workflow

### Attacks
- Deauth flood (all clients or one client)
- MDK3 beacon flooding (options + SSID file)
- MDK3 authentication DoS
- WPA handshake / WEP IV capture workflows
- Reaver WPS (NetHunter chroot path when configured)

### Other
- Background use with optional notification
- Copy commands / MACs to clipboard
- Bundled tools for supported ABIs; Nexmon utilities for BCM4339 where applicable
- **Configurable** enable / disable monitor commands and optional **`mon_check`** shell snippet (exit **0** = in monitor mode)
- Crack `.cap` files with a wordlist
- **Custom actions** on AP or station
- Sort / filter APs and stations
- Export gathered data
- **Aliases** by MAC

### Monitor mode control (this fork)

- **Floating action control** (bottom-right): outer **ring** = **desired** monitor on (green) / off (red); **inner disk** = **detected** state from `mon_check` (green / red / gray if unknown).
- **Default desired state is ON** (persisted). Tapping toggles desired on/off.
- **While desired and detected disagree** (and the probe is non-null), a **spinner** appears between ring and core and the control **does not accept taps** (avoids hammering `su` during transitions).
- **Desired OFF:** a background loop tears down **airodump-ng**, **aireplay-ng**, MDK3, **aircrack-ng**, and **reaver** as applicable, then runs your **disable monitor** command. Toolbar **Start/Stop** shows **Start** and stays **disabled** until monitor is allowed again. Drawer entries and other capture/injection UI stay **gated** until the FAB intent is satisfied and `mon_check` reports monitor **on** (if `mon_check` is empty, gating still follows desired OFF for enforcement, but unknown detection does not block the FAB itself).
- **Desired ON:** enable command runs on the **Android host** via one-shot `su` (not inside the NetHunter chroot bootstrap).

### Technical notes (this fork)

- **Monitor enable / disable / probe** use **one-shot host** `su -c` style execution (`Shell.runOneShotHostRoot` / `execSuCImpl`), not a long-lived pooled shell, so they behave like `adb shell su -c '…'`.
- **`disable_monMode`** may use the placeholder **`${IFACE}`**; it is expanded from Settings **Interface** (fallback `wlan0`).
- **Teardown logging:** `adb logcat -s HIJACKER/monTeardown:I` — aireplay is stopped before monitor restore where relevant; a short delay reduces races with airodump-ng.
- **NetHunter / chroot:** Reaver and chroot airodump still use the Kali environment when configured; see below.
- **Not included:** there is no separate background “watchdog” service that forces monitor mode on a timer; monitor intent is **explicit** via the FAB and Settings commands. Some noisy startup snackbars from older experiments were removed in favor of focused teardown logs.

Screenshots below are from the **original** Hijacker UI; this fork adds the **monitor FAB** and the behavior above.

<img src="https://github.com/chrisk44/Hijacker/raw/master/screenshots/airodump_view.png" width="256" hspace="2"><img src="https://github.com/chrisk44/Hijacker/raw/master/screenshots/mdk_view.png" width="256" hspace="2"><img src="https://github.com/chrisk44/Hijacker/raw/master/screenshots/reaver_view.png" width="256" hspace="2">

[More screenshots (upstream)](https://github.com/chrisk44/Hijacker/tree/master/screenshots)

## Requirements

- **Android 7.0+** (`minSdk 24`), targets **API 35**
- **Root** (Magisk, KernelSU, SuperSU, etc.)
- Monitor-capable Wi‑Fi (firmware or external adapter)

## Installation

Build from this repo, or install a release from [**this fork’s Releases**](https://github.com/Deathtanium/hijacker/releases) when published.

On first launch you may be offered **Nexmon** install or proceed to the main screen if you already use another monitor solution. If **Start** stays grayed out, use the **monitor FAB** until the inner indicator matches your intent and `mon_check` (if set) reports the right mode.

## NetHunter chroot / Reaver

Reaver can run inside the Kali NetHunter chroot via NetHunter’s `bootkali_*` scripts under `com.offsec.nethunter`.

**Mount namespace (`su -mm`).** On many Android 10+ roots, a normal app `su` can use a **per-app mount namespace** where `/data/data/com.offsec.nethunter/...` is invisible. Hijacker uses **`su -mm`** (mount-master) where possible, with fallback to plain `su`. In Magisk you can also set Hijacker’s superuser namespace to **Global**.

**Paths.** Chroot detection prefers **`ApplicationInfo.dataDir`** from NetHunter (via manifest `<queries>`), then usual script paths, then `bootkali_init` on root’s `PATH`.

If chroot checks fail only in-app: `adb logcat -s HIJACKER/chroot:I`.

**Airodump shows no networks in chroot:** the app reads **merged stdout** from the root process (stderr is merged into stdout). Use the process **output** stream, not only `getErrorStream()`, for airodump-ng lines.

## Troubleshooting

The bundled binaries are **ARM only**. In Settings, use **Test tools**; use **Copy test command** to reproduce failures in a root shell.

If the app crashes, **Send feedback** / the crash flow can prepare a report.

**Filter:** `adb logcat -s HIJACKER/monTeardown:I` for monitor teardown, `HIJACKER/chroot:I` for NetHunter path issues.

Do not file device-specific bugs for unsupported hardware or unofficial builds without logs.

Hijacker is only a **GUI** for standard tools; if an attack works in a terminal but not here, open an issue with steps and logs.

## Legal & device warning

Use only on networks you own or are authorized to test. Promiscuous / monitor use may be regulated where you live.

Nexmon / firmware flashing can **brick** or damage radios if misapplied. You are responsible for how you use this software.

## Upstream & credits

Original **Hijacker** by Christos Kyriakopoulos and contributors: [chrisk44/Hijacker](https://github.com/chrisk44/Hijacker) (GPLv3). This fork carries the same license; see the license file in the tree.

The PayPal button below points to the **original author’s** donation link.

[![paypal](https://www.paypalobjects.com/en_US/i/btn/btn_donateCC_LG.gif)](https://www.paypal.com/cgi-bin/webscr?cmd=_s-xclick&hosted_button_id=VV5TEHL8S6UQ2)
