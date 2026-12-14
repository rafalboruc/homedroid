# Physical Source Discovery Audit

Status: initial read-only code audit  
Branch: `feature/router-engine-readonly`  
Scope: Android manifest, RouterCore adapter, network tools, network discovery, Wi-Fi Direct repeater and proxy implementation. This is a scoped audit of the network-related paths inspected so far, not yet a claim that every source file in the repository has been exhaustively searched.

## Executive summary

HomeDroid currently observes Android `Network` objects and kernel interfaces, and now confirms their association through `LinkProperties.interfaceName`. It does not yet expose a reliable inventory of physical network sources.

The current empty `sources` array is therefore intentional and correct. A transport such as CELLULAR, WIFI or USB describes an Android network capability/transport; it is not, by itself, a durable identity for a SIM, modem, Wi-Fi radio, USB adapter or physical cable.

No changes to routing, tethering, firewall, NAT or forwarding are part of this audit.

## Existing evidence in the inspected code

### 1. Android Network and kernel netdev

`RouterInterfaceManager` reads:

- `ConnectivityManager.allNetworks`
- `getNetworkCapabilities(network)`
- `getLinkProperties(network)`
- `LinkProperties.interfaceName`
- link addresses, routes and DNS servers
- Java `NetworkInterface` inventory, including name, state, MTU, addresses and ifIndex

The exact `interfaceName` match is now used to build a confirmed Android Network ↔ kernel-interface binding. This proves the logical-to-kernel association, not the physical origin of the network.

### 2. Cellular / SIM / modem

Observed in the inspected Router adapter:

- CELLULAR transport is exposed when Android reports `TRANSPORT_CELLULAR`.
- The current model can expose network addresses, routes, DNS, validation, metering and roaming state.
- No SIM identity, subscription identity, modem identity, radio identity or slot mapping is currently populated in `PhysicalSource`.

The inspected main manifest does not declare `READ_PHONE_STATE`, `READ_PHONE_NUMBERS` or `READ_PRIVILEGED_PHONE_STATE`. No TelephonyManager or SubscriptionManager integration was found in the inspected network-related files. This is not yet a repository-wide proof that no such code exists elsewhere.

Do not infer a physical modem or SIM from CELLULAR transport or from an interface name such as `rmnet0`.

### 3. Wi-Fi

Existing observations:

- RouterCore reports WIFI transport and its associated Android Network.
- `NetworkTools.state()` attempts to read SSID from the active network's `WifiInfo` (or the legacy WifiManager connectionInfo path); failure or unavailable SSID is represented as null.
- `WifiRepeater` uses `WifiP2pManager` to create a Wi-Fi Direct group. It records the group interface, local address and the group client list.
- The repeater requires `NEARBY_WIFI_DEVICES` on Android 13+ or location permission on earlier versions.
- The manifest declares `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` only through API 32, and `NEARBY_WIFI_DEVICES` with `neverForLocation`.

Limits:

- The Wi-Fi Direct group is a separate P2P operating mode, not a complete inventory of the phone's Wi-Fi radio or all associated clients.
- SSID visibility is not a physical radio identity.
- A WIFI transport does not identify a particular radio, band, chipset or antenna.
- Do not assume Wi-Fi client/AP concurrency from the existence of the P2P repeater; the implementation explicitly checks whether the phone remains connected to its own Wi-Fi after group creation.

### 4. USB / RNDIS / Ethernet

Observed:

- RouterInterfaceManager recognizes `TRANSPORT_USB` on Android S+ and reports it as USB transport.
- The tested phone exposed Android Network ↔ `rndis0` with a confirmed interface-name association.
- The current code does not establish which physical USB device, cable, host, tethering session or gadget function produced that network.
- The inspected manifest and network-related files do not show a dedicated USB-device inventory or a Router adapter for tethering control.

A confirmed `rndis0` binding means Android's Network maps to that kernel netdev. It does not prove a specific external USB peer or that HomeDroid can manage tethering.

Ethernet is represented as a possible Android transport, but the inspected Router adapter does not enumerate a physical Ethernet controller or cable identity.

### 5. Bluetooth

- RouterCore can represent BLUETOOTH transport.
- The inspected Router adapter does not establish a Bluetooth PAN device, peer, adapter identity or physical-source record.
- No Bluetooth network-source adapter was identified in the inspected files.

### 6. Network discovery and proxy

- `NetworkDiscovery` performs bounded, on-demand mDNS/DNS-SD, SSDP and TCP discovery on a selected local Android Network. It discovers reachable LAN devices/services, not the phone's physical uplink hardware.
- `WifiRepeater` creates a Wi-Fi Direct group and uses `ProxyServer` to proxy selected client traffic. This is not IP forwarding, NAT or a general system tethering implementation.
- These modules must not be used as evidence that the phone exposes full physical-source inventory or router control.

## Manifest and platform baseline

The inspected `app/src/main/AndroidManifest.xml` declares, among other permissions:

- `INTERNET`
- `ACCESS_NETWORK_STATE`
- `ACCESS_WIFI_STATE`
- `CHANGE_WIFI_STATE`
- `CHANGE_WIFI_MULTICAST_STATE`
- `NEARBY_WIFI_DEVICES`
- `ACCESS_FINE_LOCATION` and `ACCESS_COARSE_LOCATION` capped at API 32

The inspected main manifest does not declare telephony permissions such as `READ_PHONE_STATE`. Build configuration currently specifies minSdk 26, targetSdk 36 and compileSdk 36.

Manifest declarations alone do not prove runtime permission grants, OEM support, carrier privileges or the availability of privileged APIs.

## Current RouterCore representation

- `sources = emptyList()` remains correct until a source has a defensible identity and evidence.
- `AndroidNetwork.transports` records Android's reported transport set.
- `KernelInterface` records the netdev visible to the app process.
- `InterfaceBinding` records only evidence-backed relationships.
- `zone` remains UNKNOWN; no HOST / UPLINK / DOWNLINK role is inferred from transport or interface naming.
- Physical source identity remains null.

## Recommended next read-only investigation

1. Perform a repository-wide search for `TelephonyManager`, `SubscriptionManager`, `TelephonyCallback`, `WifiManager`, `WifiInfo`, `WifiNetworkSpecifier`, `WifiNetworkSuggestion`, `WifiP2pManager`, `UsbManager`, `UsbDevice`, `TetheringManager`, `EthernetManager`, `BluetoothPan`, `NetworkStatsManager`, and relevant permission checks.
2. Inspect all manifest overlays and the merged manifest to confirm the effective permission set.
3. For each candidate API, document Android version gates, required permissions, user-consent requirements, carrier/OEM restrictions, and whether it returns a physical identity or only a logical network/transport.
4. Only then design source-specific read-only adapters and evidence/confidence rules.
5. Keep all operational controls out of scope until capabilities and ownership boundaries are proven.

## Safety and modeling rules

- Never equate Android transport, physical source, Android Network and kernel netdev.
- Never derive source identity from interface-name conventions, SSID, IP address or transport alone.
- Keep unknown or ambiguous relationships explicit.
- Do not request sensitive telephony permissions merely to populate a speculative inventory.
- Do not modify system routing, tethering, firewall, NAT or forwarding during discovery.
