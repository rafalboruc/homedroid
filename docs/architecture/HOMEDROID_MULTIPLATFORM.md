# HomeDroid Multiplatform Architecture
**Status:** architecture proposal / implementation target  
**Decision:** one HomeDroid platform with Android and Linux (initially Fedora) runtimes.

## 1. Purpose

HomeDroid is to evolve from an Android-hosted application into a multiplatform system. Android and Fedora must be able to run HomeDroid independently, expose the same product-level concepts and cooperate as peers.

This document records the agreed direction. It does **not** claim that a Fedora runtime, Linux adapter, common core extraction, or cross-platform device protocol has already been implemented.

The first compatibility target is Fedora Linux. The architecture should avoid Fedora-only assumptions in shared contracts so that other supported Linux distributions can be added later.

## 2. Architectural principles

1. **One product, one core model.** Shared business rules, configuration semantics, device identity concepts, capability vocabulary and protocol contracts must not fork by operating system.
2. **Platform adapters own OS integration.** Android-specific and Linux-specific APIs stay behind platform interfaces. Shared code must not call Android SDK or Linux commands directly.
3. **Peer autonomy.** Every HomeDroid node can operate locally when other nodes or the network are unavailable. Cooperation must not be required for startup or basic local operation.
4. **Capability-based behavior.** A node advertises what it can actually do. The UI and orchestration layer must not assume that every node has cellular, SIM, Wi-Fi AP, Bluetooth, USB host, camera or other hardware.
5. **Explicit authority.** Discovery and connectivity do not automatically grant control. Remote actions require authentication, authorization and an explicit policy.
6. **Preserve the Android product.** Fedora is added as a second runtime; the existing Android experience must not be destabilized to make Linux fit.
7. **No duplicated UI product.** Reuse the existing web dashboard and shared web assets wherever practical. Native Android-only screens may remain Android-specific when they depend on Android facilities.

## 3. Logical architecture

```text
                       HomeDroid system
                              |
             +----------------+----------------+
             |                                 |
      HomeDroid Android                 HomeDroid Fedora
             |                                 |
      Android adapter                    Linux adapter
             |                                 |
      Android services                 Linux services
             |                                 |
             +---------- HomeDroid Link ------+
                              |
                   Other HomeDroid nodes
```

Each runtime is composed of the following logical layers:

- **Shared Core:** product rules, domain models, configuration, capability model, lifecycle abstractions and platform-neutral orchestration.
- **Platform Adapter:** implementation of the Core's platform contracts using the host operating system.
- **Local Runtime:** process supervision, startup/shutdown, health reporting, local API and persistence.
- **Presentation:** the common web dashboard and API contract, plus optional native platform UI.
- **HomeDroid Link:** authenticated peer discovery, pairing, capability exchange, health and authorized remote operations.

These are logical boundaries, not a mandate to create a particular module or programming language before the repository has been audited.

## 4. Platform responsibilities

### 4.1 Android runtime

The Android adapter remains responsible for facilities exposed by Android, including where applicable:

- telephony, SIM and mobile-network state through supported Android APIs;
- Android connectivity and Wi-Fi APIs;
- Android Bluetooth APIs;
- Android USB host/peripheral APIs and storage access;
- camera, microphone, battery and device information;
- Android lifecycle, foreground-service and permission behavior;
- Android Keystore and platform-specific secret storage.

Android restrictions remain real constraints. The shared Core must receive the actual permission and capability state rather than treating an unavailable operation as successful.

### 4.2 Fedora / Linux runtime

The Linux adapter is responsible for equivalent host facilities. Initial integration candidates:

| Concern | Linux integration candidate | Boundary |
|---|---|---|
| Network links, addresses, routes, Wi-Fi | NetworkManager D-Bus API / libnm | Adapter only |
| Cellular modems and SIM state | ModemManager D-Bus API | Adapter only; hardware and driver dependent |
| Routing and packet forwarding | Linux networking APIs, `iproute2` | Privileged adapter |
| Firewall and NAT | nftables | Privileged adapter |
| Bluetooth | BlueZ D-Bus API | Adapter only |
| USB discovery | udev and Linux USB subsystem | Adapter only |
| Process lifecycle and boot startup | systemd | Runtime integration |
| Secrets | system keyring / system credential facilities, selected after security review | Adapter only |

NetworkManager is the default Fedora network-management service and exposes a D-Bus API; mobile broadband support can be provided through ModemManager. Actual support depends on kernel drivers, firmware, device mode and permissions. These are integration candidates, not promises that every device is supported.

The Linux runtime must not shell out to arbitrary commands assembled from UI input. Where a command-line utility is unavoidable, arguments must be structured, validated and invoked without a shell. Prefer stable D-Bus or library interfaces for long-lived integrations.

### 4.3 Privilege separation

The Fedora runtime must not run the whole dashboard or general application logic as root.

Use a least-privilege design:
- unprivileged HomeDroid service for Core, API, dashboard and peer communication;
- narrowly scoped privileged helper or system service for operations that genuinely require elevated permissions;
- explicit allow-listed operations and validated arguments;
- auditable authorization decisions;
- no general-purpose remote root shell.

The exact helper mechanism and PolicyKit/systemd integration are implementation decisions to be made during the Linux adapter design.

## 5. Shared contracts

The following platform-neutral contracts should be defined or consolidated during the repository audit:

- `DeviceIdentity`: stable logical identity and device metadata;
- `PlatformInfo`: operating system, version, architecture and runtime version;
- `Capability`: a named capability with availability, state and optional constraints;
- `NetworkInterface`: normalized interface identity, type, state and addresses;
- `Modem` / `SimSlot`: normalized modem and SIM state, without assuming all platforms expose the same fields;
- `OperationRequest` / `OperationResult`: typed, validated operations with explicit outcomes;
- `HealthSnapshot`: runtime and subsystem health;
- `PeerDescriptor`: authenticated peer identity, endpoint information and advertised capabilities.

Contracts must represent unsupported, unavailable, permission-denied, busy and error states distinctly. Missing hardware must not be represented as a runtime failure.

Platform-specific details may be exposed as optional, namespaced extension data. They must not leak into shared business rules as mandatory fields.

## 6. Device identity and capabilities

Every node should expose a stable logical identity independent of its current IP address or hostname. Identity must not be derived solely from a network interface MAC address.

Minimum peer metadata:

| Field | Meaning |
|---|---|
| `deviceId` | Stable HomeDroid identity |
| `displayName` | User-facing name |
| `deviceType` | Phone, computer, server or another declared type |
| `platform` | Android or Linux |
| `platformVersion` | OS version |
| `homeDroidVersion` | Runtime version |
| `protocolVersion` | Link protocol version |
| `capabilities` | Actual advertised capability set |
| `status` | Online / degraded / unavailable state |

Capability examples include `network.wifi.station`, `network.wifi.access_point`, `network.routing`, `cellular.modem`, `cellular.sms`, `bluetooth`, `usb.host`, `usb.peripheral`, `storage.removable` and `camera`.

A capability advertisement is descriptive, not an authorization grant. Each operation must still be authorized and checked against current hardware and permission state.

## 7. HomeDroid Link: peer cooperation

Android and Fedora are peers. Neither is inherently the master or mandatory server for the other.

The Link layer is responsible for:

1. local-network discovery and an explicit fallback for manually added peers;
2. secure pairing with user-visible confirmation;
3. mutual authentication and protected transport;
4. protocol-version negotiation;
5. exchange of identity, health and capability snapshots;
6. authorized status queries and remote operations;
7. reconnect behavior, expiry and revocation of peer credentials.

Discovery messages must not carry secrets. A discovered node remains untrusted until pairing/authentication completes. Remote control must be separately authorized from read-only status access.

The protocol should use versioned, typed messages and stable error codes. Transport details (for example HTTPS with mutual TLS) are to be selected and documented in a dedicated protocol specification before implementation.

## 8. Startup and user experience

The goal is equivalent product behavior, not identical operating-system mechanics.

- **Android:** retain the existing app entry point, lifecycle integration, permissions and foreground-service behavior.
- **Fedora:** provide a systemd-managed runtime for background operation and a desktop entry / browser shortcut for opening the same dashboard.
- Both platforms expose the same core status model, configuration semantics and web dashboard wherever practical.
- Startup failure of an optional subsystem must not prevent the entire HomeDroid runtime from starting.
- A peer being offline must not prevent local startup or local administration.

A Fedora installer, systemd unit, package format and upgrade/rollback flow are separate deliverables; this document does not prescribe or install them.

## 9. Security model

- Pairing is explicit and revocable.
- Peer identity is cryptographically authenticated.
- Read-only observation and state-changing control are distinct permissions.
- Every privileged operation is validated by the local platform adapter.
- Secrets are stored using the host platform's secure storage facilities and are never copied in peer discovery messages.
- Network configuration changes must be transactional where possible, with a recovery path to avoid locking out the administrator.
- Logs must avoid credentials, SIM secrets, tokens and other sensitive values.
- The system must remain safe when a peer disconnects midway through an operation.

## 10. Repository and implementation strategy

Work is incremental and must preserve a working Android baseline.

### Phase 0 — repository audit

- Map the current Android app, RouterCore, RouterApi, platform-specific code, dashboard assets, persistence and existing cluster/desktop protocols.
- Identify code that is already platform-neutral and code coupled to Android SDK.
- Record current tests and the existing behavior that must remain unchanged.
- Do not move or rewrite modules before this map exists.

### Phase 1 — contract boundary

- Define platform interfaces around the existing implementation.
- Move only genuinely platform-neutral models and rules into shared code.
- Keep Android behavior behind the Android adapter.
- Add contract tests and Android regression tests.

### Phase 2 — Fedora runtime skeleton

- Create a Linux runtime and adapter without replacing Android code.
- Implement read-only inventory first: OS, interfaces, routes, modem presence, USB and Bluetooth visibility where available.
- Add systemd lifecycle integration only after the runtime can start and stop safely as an ordinary user process.
- Keep privileged network changes disabled until authorization and rollback behavior are tested.

### Phase 3 — functional Linux integration

- Add network management, modem operations, routing/firewall and other capabilities one subsystem at a time.
- Gate every feature by detected hardware, driver support and permissions.
- Verify that Fedora local operation works without an Android peer.

### Phase 4 — HomeDroid Link

- Specify and implement pairing, identity, capability exchange, health and authorized operations.
- Test Android-to-Fedora and Fedora-to-Android communication.
- Test offline operation, peer revocation, reconnects and protocol-version mismatch.

### Phase 5 — compatibility and release

- Run shared contract tests on both platforms.
- Run Android regression tests and Fedora integration tests on real hardware.
- Document supported Fedora versions, architectures, hardware requirements and known limitations.
- Publish Linux packages only after installation, upgrade, rollback and privilege boundaries are verified.

## 11. Acceptance criteria

The multiplatform architecture is not complete until all of the following are demonstrated:

- Android continues to start and operate with no regression in existing supported features.
- Fedora starts HomeDroid independently and exposes the common dashboard/API.
- Each platform reports real capabilities rather than assumed capabilities.
- Both platforms continue local operation when the peer is offline.
- Pairing is explicit, authenticated and revocable.
- Remote actions are authorized and constrained by the receiving platform.
- A platform-specific failure is reported accurately and does not corrupt shared state.
- Shared contract tests pass on both runtimes.
- Fedora network changes have tested recovery behavior and do not require running the complete application as root.

## 12. Reference documentation

- [Fedora: NetworkManager](https://fedoraproject.org/wiki/Tools/NetworkManager) — default network configuration service and D-Bus integration.
- [NetworkManager upstream documentation](https://networkmanager.dev/docs/) — API and developer documentation.
- [ModemManager](https://modemmanager.org/) — mobile broadband modem management.
- [systemd documentation](https://www.freedesktop.org/wiki/Software/systemd/) — service and system lifecycle integration.
- [nftables documentation](https://www.netfilter.org/projects/nftables/) — Linux packet filtering and NAT.

---

**Decision summary:** HomeDroid is one multiplatform system. Android and Fedora are independent peer runtimes built around shared product contracts and logic, with OS-specific adapters and a secure, capability-aware link between nodes. Implementation begins with an audit, not a rewrite.
