# Android 17 / API 37 — network and Wi-Fi audit

**Status:** first implementation pass  
**Date:** 2026-12-14  
**Scope:** HomeDroid Router, local-network access, NSD/mDNS, SSDP, Wi-Fi and tethering  
**Current app baseline:** `compileSdk=37`, `targetSdk=36`, `minSdk=26`, Android Gradle Plugin `9.4.1`

## Executive decision

Android 17 is API 37. The phone can run an app compiled against API 36; however, behavior changes that are gated by target SDK 37 are not automatically enabled for this app.

Do **not** raise `targetSdk` to 37 until the local-network permission flow and all affected network operations have been tested. Do not add or request `ACCESS_LOCAL_NETWORK` while the app targets API 36: Android's migration guide explicitly says apps targeting API 36 or lower must not declare or request it. On Android 17, those legacy-target apps retain implicit local-network access through `INTERNET`.

## 1. Local Network Protection (LNP)

Starting on Android 17 (API 37), LNP is enforced for apps targeting API 37 or higher. For such apps, local-network traffic is blocked by default until the dangerous runtime permission `android.permission.ACCESS_LOCAL_NETWORK` is declared and granted.

Affected operations include:

- outgoing and incoming TCP to local-network addresses;
- UDP unicast, multicast and broadcast, both send and receive;
- raw-socket and library traffic;
- mDNS and SSDP discovery;
- framework operations such as `NsdManager`;
- local-network requests from WebView inherit the host app's permission state.

Internet and cellular traffic are not generally blocked by this permission. A DNS request to a DNS server on a local network at port 53 is an explicit exception.

### HomeDroid code paths affected

| Existing code path | Local-network operation | API 37 treatment |
|---|---|---|
| `NetworkDiscovery.Scan.ssdp()` | UDP multicast M-SEARCH to 239.255.255.250:1900 and UDP receive | Requires broad local-network access |
| `NetworkDiscovery.Scan.browse()` | `NsdManager` mDNS/DNS-SD discovery and service resolution | Requires broad access for unrestricted discovery; picker flow can grant access to one selected service |
| `NetworkDiscovery.scan()` TCP sweep | TCP connects across the local IPv4 /24 | Requires broad local-network access |
| `NetworkTools.tcp()` | Direct TCP probe to a user-supplied host | Local destinations require access; internet destinations remain usable |
| Network tools running in Alpine/proot | nmap, ping/traceroute, curl/iperf and DNS tools | Local destinations are subject to LNP at the network stack; handle permission-related failures distinctly from host-offline results |
| Dashboard WebView / embedded web content | Requests to local devices | Inherits app local-network permission state |

The permission is enforced in the networking stack, not only in Java/Kotlin APIs. Catching an exception around one API is not a complete migration.

## 2. Permission strategy

HomeDroid's Router and device-management use case needs broad, persistent LAN access: device inventory, local service discovery, direct device connections and diagnostics. Therefore the primary path for the full Router experience is the runtime `ACCESS_LOCAL_NETWORK` permission.

Before moving to target 37:

1. Add `ACCESS_LOCAL_NETWORK` to the manifest in the same release that raises target SDK to 37.
2. Add a user-facing explanation on the Router / Network Discovery surface before requesting it.
3. Request it at runtime only on Android 17+ when target SDK is 37+.
4. Check the grant before starting LAN discovery and before retrying local operations.
5. On denial or later revocation, preserve inventory and internet diagnostics, but mark LAN discovery/connection unavailable. Never report a failed permission-gated scan as proof that devices are offline.
6. Re-check permission when returning to the app / before a new operation; do not cache a grant indefinitely.

### Privacy-preserving alternative

Android 17's `NsdManager` service picker (`DiscoveryRequest.FLAG_SHOW_PICKER`) lets the user select a specific service. A selected service can then be resolved/connected to without granting broad LAN access. This is appropriate for a user-initiated “connect to one device” flow.

It does **not** replace HomeDroid's full subnet inventory, SSDP discovery, or broad IoT/router diagnostics. Keep it as a future narrow-access mode, not as a substitute for the full Router permission.

## 3. Wi-Fi audit

Existing Router inventory uses public `WifiManager` APIs to read:

- supported frequency bands and concurrency flags;
- Wi-Fi standards as reported by the platform;
- currently usable channels for STA and SoftAP modes, subject to regulatory and concurrency constraints;
- STA/client radio state.

These are capability/observation reads, not LAN traffic. `ACCESS_LOCAL_NETWORK` is not a replacement for `ACCESS_WIFI_STATE`, `NEARBY_WIFI_DEVICES`, or any privileged Wi-Fi permission.

Important distinctions retained:

- `WifiManager.wifiState` is the STA/client radio state; it is not the SoftAP/hotspot state.
- `TetheringManager` interface inventory remains the source for active tethered downstream interfaces.
- Channel inventory from usable-channel APIs is an operational/regulatory snapshot, not an exhaustive hardware catalogue.
- False values returned for Wi-Fi standards remain raw platform observations; do not override them based on frequency support.
- The current device's live snapshot confirms Wi-Fi, Bluetooth PAN and USB tethered interfaces. It does not expose a client list in the currently implemented model.

### Wi-Fi work still required

- Audit public API access to active SoftAP state, frequency/channel, bandwidth and client details against the API 37 SDK stubs and device behavior.
- Keep secrets (SSID credentials/passphrases) out of Router inventory and logs.
- Distinguish unsupported, unavailable, permission-denied and not-observed states.
- Expand channel operational-mode reporting only when the SDK contract and tests are verified.

## 4. Tethering / upstream API boundary

The current app successfully reads tethered interface names through the API available to its API 36 compile SDK.

AOSP source documents `TetheringEventCallback.onUpstreamChanged(Network?)`, but the method is not exposed by the API 36 SDK used for this app. The method appears in the platform's **system API** signature, not as a safe assumption for an ordinary app SDK. The failed API 36 compilation is decisive for the current build.

Do not reintroduce this override through reflection, hidden APIs, or a compile-only workaround. Re-check the API 37 **public SDK** signature when the API 37 platform is installed. A system API listing alone is insufficient for this ordinary app.

The public callback's tethered-client information is documented as best effort and explicitly unsuitable for security decisions. If later exposed to the ordinary SDK, it can enrich an observational client list, but must not be used as an authoritative access-control or firewall source.

## 5. Implemented in this pass

- Raised `compileSdk` to 37 while keeping `targetSdk=36` (no Android 17 target-gated behavior opt-in).
- Added `LocalNetworkAccess` policy adapter.
- The policy is required only when **both** platform API and app target SDK are 37 or higher.
- Router inventory exposes `localNetworkAccess` with platform API, target SDK, state and whether permission is required/granted.
- Router capabilities expose `local.network.access`.
- Broad `NetworkDiscovery.scan()` checks the policy before starting mDNS, SSDP or TCP scanning.
- Added unit tests for Android 16/17 and target SDK 36/37 combinations.
- Manifest and target SDK remain unchanged. No permission prompt is shown on the current target 36 build.

## 6. Migration gates before target SDK 37

- [x] Compile SDK set to API 37; AGP 9.4.1 supports API 37. Confirm local SDK Platform 37 is installed by building on the workstation.
- [ ] Build and inspect merged manifest with `ACCESS_LOCAL_NETWORK`.
- [ ] Implement the runtime rationale/request flow in the Router UI.
- [ ] Guard every local-destination path, including Alpine/proot tools and WebView entry points.
- [ ] Add a selected-device NSD picker mode for narrow, user-mediated access.
- [ ] Verify grant, denial, “don't ask again”/settings revocation and re-grant on the Android 17 phone.
- [ ] Verify internet-only operations continue when LAN permission is denied.
- [ ] Verify discovery denial is reported as permission-blocked, never “no devices found”.
- [ ] Re-check public SDK availability of tethering upstream and client callbacks; do not rely on system APIs.
- [ ] Run unit tests, instrumentation tests and a physical-device regression before changing target SDK.

## References

- Android 17 Local Network permission and migration guide: https://developer.android.com/privacy-and-security/local-network-permission
- Android 17 behavior changes: https://developer.android.com/about/versions/17/behavior-changes-17
- NsdManager API: https://developer.android.com/reference/android/net/nsd/NsdManager
- TetheringManager API: https://developer.android.com/reference/android/net/TetheringManager
- AOSP public/system API signature distinction: https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/api/
