# Physical Source Discovery Audit

> **Historical snapshot (2026-12-14):** this scoped audit inspected the then-current `feature/router-engine-readonly` branch and device baseline. Its branch-specific inventory statements are not a description of current `main`. For the later read-only RouterCore/Interface Manager implementation, see [the current-main audit](AUDIT.md#13-weryfikacja-implementacji-na-main--2026-12-18). The original device observations remain historical evidence, not a new runtime test.

Status: read-only audit, first device-backed baseline recorded  
Last updated: 2026-12-14  
Branch: feature/router-engine-readonly  
Scope: Android manifest, repository source search under app/src, RouterCore adapter, network tools, device address selection, network discovery, Wi-Fi Direct repeater and proxy implementation. This is a scoped audit of the network-related paths inspected so far; it is not a claim that every Android/OEM facility or every generated manifest has been exhaustively evaluated.

## Executive summary

HomeDroid currently observes Android Network objects and kernel interfaces, and confirms their association through LinkProperties.interfaceName when Android supplies a matching interface present in the kernel inventory. It does not yet expose a reliable inventory of physical network sources.

The current empty sources array is intentional and correct. A transport such as CELLULAR, WIFI or USB describes an Android network capability/transport; it is not, by itself, a durable identity for a SIM, modem, Wi-Fi radio, USB adapter, physical cable or remote USB peer.

A real-device snapshot from 2026-12-14 confirmed four Android Network to kernel-netdev associations: CELLULAR to rmnet0, CELLULAR to rmnet1, WIFI to swlan0 and USB to rndis0. These are confirmed logical-to-kernel associations only. They do not identify the physical source behind each network.

No changes to routing, tethering, firewall, NAT or forwarding are part of this audit.

## Evidence and audit method

The source search was run under app/src for these API and type names:

- TelephonyManager, SubscriptionManager, TelephonyCallback
- WifiManager, WifiInfo, WifiP2pManager
- UsbManager, UsbDevice
- TetheringManager, EthernetManager, BluetoothPan
- NetworkStatsManager, ConnectivityManager, NetworkInterface

Relevant hits were found in RouterInterfaceManager.kt, NetworkTools.kt, Device.kt, WifiRepeater.kt, Dashboard.kt, Alpine.kt, Mcp.kt, WakeOnLan.kt, Cluster.kt, ServerService.kt and NetworkDiscovery.kt. Some hits are generic network enumeration or multicast/lock usage, not physical-source discovery.

No hits were found under app/src for TelephonyManager, SubscriptionManager, TelephonyCallback, UsbManager, UsbDevice, TetheringManager, EthernetManager, BluetoothPan or NetworkStatsManager. This is evidence about the searched source tree and identifiers, not proof that Android or the device lacks those facilities. The search does not cover every possible reflection, shell command, native library, OEM API or generated dependency.

The source manifest inspected was app/src/main/AndroidManifest.xml. Build-generated manifests were not treated as source manifests.

## Existing evidence in the inspected code

### 1. Android Network and kernel netdev

RouterInterfaceManager reads:

- ConnectivityManager.allNetworks
- getNetworkCapabilities(network)
- getLinkProperties(network)
- LinkProperties.interfaceName
- link addresses, routes and DNS servers
- Java NetworkInterface inventory, including name, state, MTU, addresses and ifIndex

The exact interfaceName supplied by LinkProperties is matched against the kernel-interface inventory. A successful match creates a confirmed Android Network to kernel-interface binding. This proves the logical-to-kernel association, not the physical origin of the network.

The binding builder preserves unmatched Android Networks and unmatched kernel interfaces as separate UNKNOWN bindings. It also permits multiple Android Networks to reference one kernel interface if Android reports that relationship. It does not derive zones or physical-source identity.

### 2. Cellular / SIM / modem

Observed:

- CELLULAR transport is exposed when Android reports TRANSPORT_CELLULAR.
- The current model can expose network addresses, routes, DNS, validation, metering and roaming state.
- No SIM identity, subscription identity, modem identity, radio identity or slot mapping is currently populated in PhysicalSource.
- The repository source search described above found no TelephonyManager, SubscriptionManager or TelephonyCallback references under app/src.
- The inspected main manifest does not declare READ_PHONE_STATE, READ_PHONE_NUMBERS or READ_PRIVILEGED_PHONE_STATE.

Do not infer a physical modem or SIM from CELLULAR transport or from an interface name such as rmnet0.

### 3. Wi-Fi

Existing observations:

- RouterCore reports WIFI transport and its associated Android Network.
- NetworkTools.state() reads the active Android Network and its LinkProperties, then attempts to read SSID from WifiInfo on API 29+ or the legacy WifiManager.connectionInfo path on earlier versions. An unavailable or hidden SSID is represented as null.
- Device.dashboardIpv4() considers Android Networks with WIFI or ETHERNET transport when selecting an address for the dashboard. Device.localIps() enumerates local IPv4 addresses from up, non-loopback kernel interfaces. These are dashboard-address helpers, not physical Wi-Fi inventory.
- WifiRepeater uses WifiP2pManager to create a Wi-Fi Direct group. It records the group interface from WifiP2pGroup.interface, obtains an IPv4 address by looking up that exact interface with NetworkInterface.getByName(), and records the group client list.
- WifiRepeater also enumerates local interface addresses for its proxy policy. This is address awareness, not source identification.
- The repeater requires NEARBY_WIFI_DEVICES on Android 13+ or location permission on earlier versions.

Manifest declarations relevant to this path include ACCESS_WIFI_STATE, CHANGE_WIFI_STATE, NEARBY_WIFI_DEVICES with neverForLocation, ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION capped at API 32, and the optional Wi-Fi Direct feature declaration.

Limits:

- The Wi-Fi Direct group interface is directly observed, but the inspected code does not establish a confirmed association between that P2P interface and an Android Network through LinkProperties.interfaceName.
- The Wi-Fi Direct group is a separate P2P operating mode, not a complete inventory of the phone's Wi-Fi radio or all associated clients.
- SSID visibility is not a physical radio identity.
- A WIFI transport does not identify a particular radio, band, chipset or antenna.
- Do not assume Wi-Fi client/AP concurrency from the existence of the P2P repeater; the implementation checks whether the phone remains connected to its own Wi-Fi after group creation.

### 4. USB / RNDIS / Ethernet

Observed:

- RouterInterfaceManager recognizes TRANSPORT_USB on Android S+ and reports it as USB transport.
- The tested phone exposed an Android Network to rndis0 association confirmed through LinkProperties.interfaceName.
- The current code does not establish which physical USB device, cable, host, tethering session or gadget function produced that network.
- The source search found no UsbManager, UsbDevice or TetheringManager references under app/src.
- The inspected manifest and network-related files do not show a dedicated USB-device inventory or a Router adapter for tethering control.

A confirmed rndis0 binding means Android's Network maps to that kernel netdev. It does not prove a specific external USB peer or that HomeDroid can manage tethering.

Ethernet is represented as a possible Android transport, and Device.dashboardIpv4() may use an Ethernet Network when selecting a dashboard address. The inspected Router adapter does not enumerate a physical Ethernet controller, port or cable identity. No EthernetManager reference was found under app/src.

### 5. Bluetooth

- RouterCore can represent BLUETOOTH transport.
- The source search found no BluetoothPan reference under app/src.
- The inspected Router adapter does not establish a Bluetooth PAN device, peer, adapter identity or physical-source record.
- No Bluetooth network-source adapter was identified in the inspected files.

### 6. Network discovery, proxy and other network consumers

- NetworkDiscovery performs bounded, on-demand mDNS/DNS-SD, SSDP and TCP discovery on a selected local Android Network. It discovers reachable LAN devices/services, not the phone's physical uplink hardware.
- WifiRepeater creates a Wi-Fi Direct group and uses ProxyServer to proxy selected client traffic. This is not IP forwarding, NAT or a general system tethering implementation.
- NetworkTools provides diagnostics and observations such as interfaces, active-network gateway, DNS and optional SSID. It is not a physical-source inventory or routing controller.
- Device provides local address and dashboard-address selection helpers. It is not a complete network-interface or physical-device inventory.
- Other NetworkInterface and ConnectivityManager references found in modules such as Dashboard, Alpine, Mcp and WakeOnLan serve their respective application functions; their presence alone does not establish physical-source discovery.

These modules must not be used as evidence that the phone exposes full physical-source inventory or router control.

## Manifest and platform baseline

The inspected app/src/main/AndroidManifest.xml declares, among other permissions:

- INTERNET
- ACCESS_NETWORK_STATE
- ACCESS_WIFI_STATE
- CHANGE_WIFI_STATE
- CHANGE_WIFI_MULTICAST_STATE
- NEARBY_WIFI_DEVICES
- ACCESS_FINE_LOCATION and ACCESS_COARSE_LOCATION capped at API 32

The manifest also contains permissions for camera, microphone, foreground services, notifications, boot, storage and other application features. Those declarations do not establish additional router capabilities.

The inspected main manifest does not declare telephony permissions such as READ_PHONE_STATE. The source search did not find direct telephony, USB-device, tethering-manager, Ethernet-manager, Bluetooth-PAN or NetworkStatsManager API references under app/src.

Manifest declarations alone do not prove runtime permission grants, OEM support, carrier privileges or the availability of privileged APIs. The effective merged manifest and packaged ARM64 debug manifest were compared on 2026-12-14; runtime grants remain a separate device-level question.

## Real-device baseline — 2026-12-14

The read-only inventory endpoint was queried on the tested Android phone after installing the build containing the LinkProperties.interfaceName field and confirmed-binding logic.

Android Networks reported:

| Android Network | Transport | Interface from LinkProperties | Address / notable data |
|---|---|---|---|
| android-network-64 | CELLULAR, active | rmnet0 | 10.163.15.125/24; default gateway 10.163.15.1; DNS 193.47.158.254 and 193.47.158.255 |
| android-network-65 | CELLULAR, inactive | rmnet1 | 2a00:1981:31ab:3756::1/64; IPv6 default route via fe80::3 |
| android-network-6f | WIFI, inactive | swlan0 | 10.85.84.237/24 |
| android-network-72 | USB, inactive | rndis0 | 10.19.15.66/24 |

The kernel inventory also contained dummy0 and lo. These had no matching Android Network in this snapshot and remained kernel-only UNKNOWN bindings.

The resulting bindings for rmnet0, rmnet1, swlan0 and rndis0 had confidence CONFIRMED because the interface names came directly from LinkProperties.interfaceName and matched the kernel-interface inventory. Their zone remained UNKNOWN and physicalSourceId remained null. dummy0 and lo remained unbound UNKNOWN interfaces.

The inventory returned an empty sources array and no warnings. This is the expected result with the current evidence model: Android Network and kernel-interface topology is observable, while physical source identity is not yet established.

Network keys are snapshot/session identifiers and must not be treated as durable physical identifiers. In particular, the USB network key changed between observations while the reported interface relationship remained meaningful.

## Current RouterCore representation

- sources = emptyList() remains correct until a source has a defensible identity and evidence.
- AndroidNetwork.transports records Android's reported transport set.
- AndroidNetwork.interfaceName records the interface name supplied by LinkProperties when available.
- KernelInterface records the netdev visible to the app process.
- InterfaceBinding records only evidence-backed relationships.
- A successful exact LinkProperties.interfaceName match can set binding confidence to CONFIRMED.
- zone remains UNKNOWN; no HOST / UPLINK / DOWNLINK role is inferred from transport or interface naming.
- Physical source identity remains null.
- An absent binding is not an error and must not be filled by guessing from IP ranges, interface prefixes, SSID or transport.

## Remaining read-only investigation

1. Manifest merge and ARM64 debug packaging parity were checked on 2026-12-14; if new build flavors or manifest overlays are introduced, repeat the comparison for those variants.
2. For each candidate source API, document Android version gates, required permissions, user-consent requirements, carrier/OEM restrictions, and whether it returns a physical identity or only a logical network/transport.
3. Determine whether supported public Android APIs can expose useful Wi-Fi radio, subscription or USB-peer metadata without requesting unnecessary sensitive permissions.
4. Only then design source-specific read-only adapters and evidence/confidence rules.
5. Keep all operational controls out of scope until capabilities and ownership boundaries are proven.

## Safety and modeling rules

- Never equate Android transport, physical source, Android Network and kernel netdev.
- Never derive source identity from interface-name conventions, SSID, IP address or transport alone.
- Keep unknown or ambiguous relationships explicit.
- Do not request sensitive telephony permissions merely to populate a speculative inventory.
- Do not modify system routing, tethering, firewall, NAT or forwarding during discovery.
- Treat device-specific observations as evidence for that tested device and snapshot, not as universal Android behavior.


## Effective manifest and ARM64 package verification — 2026-12-14

The generated debug manifest at
`app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml`
was compared with the packaged ARM64 manifest at
`app/build/intermediates/packaged_manifests/debug/processDebugManifestForPackage/arm64-v8a/AndroidManifest.xml`
using Python's XML parser rather than line-oriented text matching.

Result:

- Both manifests contain exactly 25 distinct `uses-permission` declarations.
- The permission-name sets are identical: no permission exists only in the merged manifest or only in the packaged ARM64 manifest.
- All 25 declarations in the merged manifest are attributed by the manifest-merger blame report to `app/src/main/AndroidManifest.xml`; no additional permission declaration was attributed to a dependency manifest.
- The ARM64 package retains the full declarations, including `NEARBY_WIFI_DEVICES` with `usesPermissionFlags="neverForLocation"`, location permissions capped at API 32, and `WRITE_EXTERNAL_STORAGE` capped at API 29. A previous grep-based check missed some multiline XML declarations; the XML-parser comparison is authoritative for this check.
- The generated debug manifest has `android:debuggable="true"`. This is a debug-build property and must not be assumed for a release artifact.

The network-observation baseline remains based on the ordinary permissions `INTERNET`, `ACCESS_NETWORK_STATE` and `ACCESS_WIFI_STATE`. The manifest does not declare root, VPN-service, privileged telephony, system tethering, packet-filtering, NAT or forwarding permissions/capabilities. This statement concerns manifest declarations; it does not claim that a permission alone grants or denies every platform operation.

The universal packaged manifest was not included in the XML-parser parity comparison. The verified target here is the ARM64 debug artifact installed for the device test.

Runtime permission grants, special app access, OEM restrictions and carrier privileges were not established by this manifest comparison and must be audited separately if a source adapter depends on them.
