# v2rayNG (Bypass)

A minimal, side-by-side fork of **[2dust/v2rayNG](https://github.com/2dust/v2rayNG)** (GPLv3) focused on Android VPN bypass compatibility for system networking, Wi-Fi Calling, and cross-SIM Backup Calling / IMS.

For full documentation, configuration guides, GeoIP/Geosite files, and upstream support, please refer to the official **[2dust/v2rayNG repository](https://github.com/2dust/v2rayNG)** and **[v2rayNG Wiki](https://github.com/2dust/v2rayNG/wiki)**.

---

## What This Fork Adds

- **Android `VpnService.Builder.allowBypass()` toggle** (`Settings → VPN Settings → Allow apps to bypass VPN`, enabled by default in the `bypass` flavor):
  Allows apps and Android system services that explicitly bind to underlying networks (such as Wi-Fi Calling, Backup Calling / C-IWLAN, and IMS services) to bypass the VPN tunnel instead of being forced through high-priority VPN routing rules.
- **Per-app proxy system & IMS protection:**
  Adds a **Show system apps** toggle and a one-tap **Protect system & IMS apps** menu action in `Settings → Per-app proxy` to exclude system UIDs and IMS/telephony packages cleanly (with safeguards against empty allowlists).
- **Side-by-side installation (`com.v2ray.ang.bypass`):**
  Uses a separate package ID, launcher name (`v2rayNG (Bypass)`), and Quick Settings tile (`v2rayNG+`) so it can be installed alongside official `v2rayNG` without conflicts. *(Only run one VPN client at a time to avoid local SOCKS port collisions.)*
- **Dedicated update feed & automated builds:**
  Built via GitHub Actions tracking official `2dust/v2rayNG` releases and `2dust/AndroidLibXrayLite` (`Xray-core`) builds, publishing signed `arm64-v8a` release APKs to [Releases](https://github.com/rahxcn/v2rayNG-bypass/releases).

---

## Downloads & Updates

- Download signed `arm64-v8a` APKs from **[Releases](https://github.com/rahxcn/v2rayNG-bypass/releases)**.
- In-app **Check for Update** checks this repository's Releases directly. *(While upstream `2.4.x` releases are marked as pre-releases, enable **Check pre-release** on the Check for Update screen.)*
- Release APKs are signed with a dedicated release key; SHA-256 checksums (`.sha256`) are published alongside every APK.

---

## Upstream Attribution & License

All core functionality, UI, and upstream maintenance belong to **[2dust/v2rayNG](https://github.com/2dust/v2rayNG)**, **[2dust/AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite)**, and **[XTLS/Xray-core](https://github.com/XTLS/Xray-core)**.

Licensed under the [GNU General Public License v3.0](./LICENSE).
