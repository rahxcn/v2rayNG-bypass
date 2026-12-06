# v2rayNG (Bypass)

A minimal, side-by-side fork of **[2dust/v2rayNG](https://github.com/2dust/v2rayNG)** (GPLv3) focused on Android VPN bypass compatibility for system networking, Wi-Fi Calling, and cross-SIM Backup Calling / IMS.

For full documentation, configuration guides, GeoIP/Geosite files, and upstream support, please refer to the official **[2dust/v2rayNG repository](https://github.com/2dust/v2rayNG)** and **[v2rayNG Wiki](https://github.com/2dust/v2rayNG/wiki)**.

---

## What This Fork Adds

- **Android `VpnService.Builder.allowBypass()` toggle** (`Settings → VPN Settings → Allow apps to bypass VPN`, enabled by default in the `bypass` flavor):
  Allows apps and Android system services that explicitly bind to underlying networks (such as Wi-Fi Calling, Backup Calling / C-IWLAN, and IMS services) to bypass the VPN tunnel instead of being forced through high-priority VPN routing rules.
- **Exclude native system & IMS UIDs** (`Settings → VPN Settings → Exclude native system & IMS UIDs`, enabled by default in the `bypass` flavor):
  In all-app or bypass mode, dynamically routes installed user-app-ID (`>= 10000`) network apps via `addAllowedApplication()` and observes package installs/updates/removals live, keeping package-less native system daemons (`appId < 10000`) and named IMS/IWLAN packages (plus shared-UID siblings) outside `tun0` without maintaining a manual allowlist.
- **Per-app proxy system & IMS protection:**
  Adds a **Show system apps** toggle and a one-tap **Protect system & IMS apps** menu action in `Settings → Per-app proxy` to exclude system UIDs and IMS/telephony packages cleanly (with safeguards against empty allowlists).
- **Side-by-side installation & isolated Tasker plugin (`com.v2ray.ang.bypass`):**
  Uses a separate package ID, launcher name (`v2rayNG (Bypass)`), Quick Settings tile (`v2rayNG+`), and flavor-isolated Tasker plugin components (`BypassTaskerActivity` / `BypassTaskerReceiver`) so it can coexist alongside official `v2rayNG` without conflicts. *(Only run one VPN client at a time to avoid local SOCKS port collisions.)*
- **Dedicated update feed & automated stable-release builds:**
  Built via GitHub Actions automatically tracking stable upstream `2dust/v2rayNG` releases and bundling each release's pinned `2dust/AndroidLibXrayLite` (`Xray-core`) build, publishing signed `arm64-v8a` release APKs to [Releases](https://github.com/rahxcn/v2rayNG-bypass/releases).

---

## Downloads & Updates

- Download signed `arm64-v8a` APKs from **[Releases](https://github.com/rahxcn/v2rayNG-bypass/releases)**.
- In-app **Check for Update** checks this repository's Releases directly. *(While upstream `2.4.x` releases are marked as pre-releases, enable **Check pre-release** on the Check for Update screen.)*
- Release APKs are signed with a dedicated release key; SHA-256 checksums (`.sha256`) are published alongside every APK.

---

## Upstream Attribution & License

All core functionality, UI, and upstream maintenance belong to **[2dust/v2rayNG](https://github.com/2dust/v2rayNG)**, **[2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)**, and **[XTLS/Xray-core](https://github.com/XTLS/Xray-core)**.

Licensed under the [GNU General Public License v3.0](./LICENSE).
