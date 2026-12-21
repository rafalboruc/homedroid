# HomeDroid Router — no-root implementation baseline

Status: capability policy for ordinary, non-root Android installations.

## Scope

A phone cannot become a transparent, general-purpose IP router merely because Android exposes network inventory or hotspot controls. This baseline describes the functions HomeDroid can honestly offer without root or privileged ROM integration.

## Capability levels

- **OBSERVE**: inventory and counters exposed to the application.
- **APP_API**: public Android APIs; device/OEM support and runtime callbacks still matter.
- **USER_CONSENT**: an explicit user grant or system-settings handoff is required.
- **SYSTEM / ROOT**: outside the ordinary-app scope; reported unavailable in the no-root profile.
- **UNAVAILABLE**: no implemented adapter or no supported public API.

## Supported baseline

- Shared read-only inventory of Android Networks, LinkProperties and visible kernel interfaces.
- Per-interface TrafficStats where supported (Android 12 / API 31+), with server-calculated byte rates.
- A bounded 100-event history stored in app-private preferences. Interface counters/rates and counter-reset events are sampled while the Router dashboard polls. Separately, a default-network callback records availability, loss, capability and link-property transitions while the foreground ServerService is alive, even when the dashboard is closed. This is not an always-on monitor after the service/process stops, and it does not infer WAN/SIM/client identity. History is cleared when app data is cleared.
- Tethering inventory callbacks through the currently implemented Android 16 / API 36+ adapter, without assuming that this reveals connected client identities.
- On Android 10+, Wi-Fi radio changes require a manual handoff to Android Settings; the current dashboard reports this requirement but does not yet provide a clickable handoff.
- Tethering control is advertised as unavailable until a real execution adapter is implemented, even on Android 16+ or when a permission path exists.
- Existing proxy/repeater services remain application-level forwarding paths; they are not transparent IP forwarding.

## Explicitly not promised

The ordinary-app build does not apply system routes, configure kernel NAT, toggle IP forwarding, install packet-level firewall rules, enumerate all hotspot clients, or perform automatic WAN failover. These require privileged platform integration or an adapter that is not present. Android VpnService can support a user-consented application VPN, but it is not equivalent to changing Android system routing/NAT for tethered clients; no Router VPN adapter is declared available until it is implemented and tested.

## Implementation guardrails

1. A capability is available only when both the Android API and the executable adapter/permission path exist.
2. Inventory evidence must not infer a physical modem, SIM-to-netdev binding, or WAN role without a confirmed mapping.
3. Every control operation must verify callback completion and read back the resulting state.
4. UI must render unavailable/permission-required operations as such, never as working switches.
5. The web panel and Android app consume one Router API and one capability catalog.
6. Existing HomeDroid firewall, proxy, DNS and repeater modules are integrated by their actual scope; none is relabelled as a kernel packet router.

## Next implementation stages

1. Expose the no-root capability catalog from the Router API and use it in both clients.
2. Add a real VpnService adapter with a consent flow only if the product needs app-scoped VPN routing.
3. Implement and verify a public tethering controller on Android 16+ where supported, with a settings handoff elsewhere; keep it unavailable until callback and read-back verification pass.
4. Extend callback coverage and validate event ordering, lifecycle cleanup and persistence on target Android/OEM builds without overstating per-client visibility.
5. Validate behavior on the target handset and OEM firmware before enabling write controls.
