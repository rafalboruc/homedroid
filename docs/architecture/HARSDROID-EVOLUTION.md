# HARSdroid — evolution direction and development workspace architecture

Status: **accepted architectural direction / roadmap; not yet implemented as a complete system**  
Working name: **HARSdroid**  
Current application/repository: **HomeDroid** (rafalboruc/homedroid)

Decision: evolve the existing HomeDroid + HARS integration toward HARSdroid. Rebranding the current application or creating a clean successor repository is a later product/architecture decision. Neither is authorized or implied now.

## 1. Vision

HARSdroid is the intended central coordination environment for the HARS ecosystem.

Android/HomeDroid becomes the always-available **HARS Hub** and primary user-facing control plane. It owns the managed project workspace and shared file store, coordinates Git synchronization, exposes approved HARS tools to AI, dispatches work to capable machines, collects build artifacts and test results, and presents one coherent workflow.

Android is the coordinator and convenient central storage server — not necessarily the machine that performs every compute-intensive task. Fedora/Linux machines remain first-class execution nodes and should perform heavyweight builds when better suited.

The target is a distributed development and operations environment, not simply an Android NAS or a chatbot with shell access.

## 2. Core architecture principles

1. **Android is the HARS Hub.** HomeDroid hosts the central project workspace, shared assets, orchestration interface, task state, and user-facing AI experience.
2. **Local workspace is the working source.** Active project files are available in Android-owned storage and can be accessed by authorized nodes over secure network protocols.
3. **Git is the version-history and collaboration layer.** Tracked source, documentation, and project configuration synchronize with configured remotes. Git remains authoritative for commits, branches, review, and history — not for large binary assets, caches, secrets, or every generated output.
4. **Builds are scheduled, not assumed to run on Android.** HARS selects an available execution node based on toolchain, architecture, resources, connectivity, and policy.
5. **Capabilities stay with their owners.** Android, Fedora, and physical HARS NODE tools remain distinct tool domains with explicit execution ownership and provenance.
6. **AI orchestrates typed operations.** AI plans and invokes constrained project, Git, build, and test tools; it does not receive unrestricted shell, filesystem, or device authority by default.
7. **Safety is enforced outside the model.** Authentication, authorization, input validation, approvals, audit, and device-local interlocks are enforced by the relevant services and NODEs.
8. **Offline and partial operation are normal states.** The Hub represents unavailable nodes, stale data, failed sync, conflicts, and incomplete tests explicitly.
9. **No single-copy assumption.** Android storage is a central working store, not the only backup. Important repositories and assets need independent backups.


### 2.2 HARS Cache

HARS Cache is the planned shared caching and repository-distribution module for the HARS ecosystem. HomeDroid/HARSdroid provides its control plane (health, policy, statistics, storage and authorized service management), while a separately declared and verified service host runs the cache engine. Squid is the initial HTTP proxy/cache candidate; Fedora package caching requires a separate repository-mirror/content-cache design because ordinary HTTPS CONNECT proxying does not cache encrypted response bodies.

The default design is LAN-only, deny-by-default, without implicit TLS interception. Cache-host placement, storage, client enrollment, upstream fallback, repository signature/checksum validation, and operational APIs must be proven before the module is called implemented.

Detailed proposal: [HARSdroid Cache Server](HARSDROID-CACHE-SERVER.md).

### 2.1 HARS Network Intelligence

HARS Network Intelligence is the shared discovery and service-observability capability for HomeDroid/HARSdroid and the wider HARS ecosystem. It is a read-only monitoring layer by default, not a network configuration manager or an unrestricted port scanner.

Its purpose is to distinguish the presence of a device on a network from the reachability of that device and the availability of individual services. An IP address or ARP entry alone must never be treated as proof that the device's application services are operational.

#### Independent observation layers

1. **Device Discovery** — discover network-visible devices and record observed IPv4/IPv6 addresses, MAC addresses where available, interface, subnet, discovery method, vendor hint, and observation time. IP-to-device associations are time-bound observations: addresses may change, MAC randomization may occur, and vendor identification is not authenticated identity.
2. **Device Reachability** — determine whether a device responds through the available network mechanisms (for example ARP/neighbor state, ICMP where permitted, or a bounded TCP connection probe). Record the method and result; do not assume every device responds to ping.
3. **Service Availability** — probe only configured or explicitly approved service endpoints, such as HTTP/HTTPS, SSH, IPP, MQTT, or HARS Gateway endpoints. Record protocol, endpoint, result, response/error class, latency, and observation time. A service failure must not automatically mark the whole device offline.

#### State model and freshness

Device state and service state are separate dimensions. The shared contract should preserve the existing freshness vocabulary — `ONLINE`, `OFFLINE`, `STALE`, `UNKNOWN`, and `UNAVAILABLE` — while retaining the underlying evidence and probe method. A service may be `UNAVAILABLE` while its host remains `ONLINE`; an old successful observation becomes `STALE`, not current availability. Absence of a response is not proof of power-off or sleep.

The UI and APIs must expose last-seen/last-checked timestamps, observation source, interface/route, and confidence or evidence where relevant. Vendor/OUI matches and IP addresses are hints only. Cryptographic device identity and HARS NODE authentication remain separate from network discovery.

#### Ownership and data flow

- **HomeDroid / HARSdroid local adapter:** discovers devices on networks and interfaces actually available to Android under platform permissions; performs bounded, policy-controlled reachability and service checks; caches observations for local/offline use. Android limitations (background execution, permissions, Wi-Fi isolation, VPN/tethering, and restricted network APIs) must be reported rather than bypassed.
- **Fedora / HARS-LAB central Machine Monitor:** remains the authoritative shared registry, aggregation, history, and API for enrolled HARS machines and ecosystem observations. HARSdroid is a client/local observer, not a competing second fleet registry.
- **Fedora and other machine agents:** contribute their own interface and service observations with source identity and timestamps.
- **HARS NODE:** reports its own authenticated identity, network status, capabilities, and local diagnostics; discovery alone never authorizes NODE operations.
- **MCP / HARS AI:** receives typed, permission-checked read tools for device inventory, reachability, service status, and history. Network discovery does not grant AI permission to change network settings, scan arbitrary external ranges, or invoke discovered services.

Observations from different machines must retain provenance and must not be merged as if they were measured from the same network vantage point. The contract should include observer identity, observed device identity (if authenticated), interface/network context, timestamp, method, and correlation ID.

#### Operational and safety policy

- Default to passive discovery and read-only checks on explicitly configured local networks.
- Use bounded timeouts, concurrency, retry rates, and polling intervals; avoid aggressive full-port scans.
- Service checks use a configured allowlist and safe protocol handshakes; do not submit credentials, print jobs, commands, or state-changing requests.
- Respect network boundaries and Android platform permissions; no silent route, tethering, firewall, or adapter changes.
- Require explicit authorization for active scans beyond the configured local subnet or for any state-changing interaction.
- Report `UNKNOWN` when the available Android/network vantage point cannot establish a result; do not invent device or service states.

#### Example: sleeping printer

A printer may retain its IP/MAC neighbor entry and answer local discovery while its HTTP management interface is not yet available. HARSdroid should report the device as discovered/reachable (with the evidence and timestamp) and its HTTP service as unavailable or unknown. After the printer wakes and HTTP responds, only the HTTP service state changes. The device's identity and network presence are not recreated, and the earlier failure must not be misreported as the printer being offline.

This capability is an architectural target; it must not be described as implemented until the relevant adapters, shared contract, UI, and tests exist.

## 3. HARS Hub storage and project workspace

Proposed Android-owned layout (logical layout; final paths depend on Android storage permissions and implementation):

    HARS/
    ├── Projects/
    │   ├── HomeDroid/
    │   ├── HARS-LAB/
    │   └── HARS-Rescue-USB/
    ├── Repository/
    │   ├── ISO/
    │   │   ├── Fedora/
    │   │   ├── Windows/
    │   │   └── Rescue/
    │   ├── Firmware/
    │   ├── SDK/
    │   └── Archives/
    ├── Shared/
    │   ├── Documentation/
    │   ├── Drivers/
    │   └── Packages/
    ├── Artifacts/
    │   ├── APK/
    │   ├── Firmware/
    │   └── Reports/
    ├── Backups/
    └── Metadata/

This is a target, not a claim that all directories or services exist today.

### Storage classes

| Class | Primary location | Git policy |
|---|---|---|
| Source code | Android project workspace | Tracked and synchronized |
| Project documentation | Android project workspace | Tracked and synchronized |
| Versioned project configuration | Android project workspace | Tracked and synchronized; secrets excluded |
| ISO images and large installers | Shared Android repository | Not committed to ordinary source Git |
| SDK/toolchain archives | Shared Android repository or node-local cache | Manifest/checksum managed; not ordinary Git blobs |
| Build caches and temporary intermediates | Build node | Never synchronized as project source |
| APK, firmware and reports | Android artifact store, optional release publication | Publish selectively; retain provenance/checksums |
| Secrets and signing keys | Dedicated protected secret storage | Never committed or copied into general workspace |

Storage management reports capacity, ownership, checksum, last use, and backup state. A nominal 50 GB allocation is a useful starting budget, not a guaranteed available capacity; actual free space and Android storage constraints must be measured.

### Project workspace contract

Each project has metadata describing:
- stable project ID and display name;
- local workspace URI/path;
- Git remote, default branch, current branch and sync policy;
- tracked/untracked/ignored file policy;
- required toolchains and build targets;
- preferred and fallback build nodes;
- test profiles and hardware dependencies;
- artifact destinations and retention policy;
- permissions and approval requirements.

Project files are accessible to authorized build nodes through a supported secure interface (initially SSH/SFTP where appropriate, later a HARS Workspace service/API). Do not expose the entire Android filesystem. Use per-project roots, least privilege, authenticated identities, and auditable access.

## 4. Git synchronization model

Git synchronization is automatic where safe, observable, and recoverable — never a blind background overwrite.

Expected behavior:
- detect local workspace changes and remote updates;
- fetch and report upstream state;
- preserve branch identity and uncommitted changes;
- commit only under an explicit user policy or approved workflow;
- push only when configured policy allows it;
- identify divergence and conflicts before attempting integration;
- never silently discard local or remote work;
- provide clear states: clean, local changes, incoming changes, diverged, conflict, offline, or error.

A project may use different policies for fetch, commit, and push. The default is conservative: automatic fetch/status; local edits remain local; commit/push require explicit configuration or approval.

Concurrent editing and Git operations across multiple machines require workspace leases or coordination locks for operations that can race. A shared folder alone is not a distributed version-control protocol. Build nodes should use a stable workspace snapshot or recorded commit/tree identity so the build result can be tied to the exact source compiled.

Large assets are stored outside ordinary Git and referenced by manifests containing stable IDs, versions, sizes, and cryptographic checksums. Git LFS or another content-addressed asset store may be evaluated, but is not assumed by default.

## 5. Distributed build and artifact workflow

Android coordinates; build nodes execute.

A build request identifies:
- project and workspace revision/snapshot;
- target and build profile;
- required toolchain and environment;
- preferred node or scheduling constraints;
- timeout and resource limits;
- expected artifacts;
- test plan and approval level.

The scheduler checks node registration, health, available toolchain, CPU/RAM/storage constraints, connectivity, and policy. It chooses a suitable node or returns a specific unavailable reason. It must not silently run an incompatible build on Android merely because no Linux node is online.

### Example workflow

User request: **“Open HARS-LAB, change the NODE configuration, build firmware, and test the device.”**

1. Resolve HARS-LAB and open its Android-hosted workspace.
2. Inspect Git branch, status, recent history, and project instructions.
3. Identify the requested NODE configuration and validate the intended change.
4. Show a reviewable diff; apply only the approved edit.
5. Run relevant static checks and project tests.
6. Record the exact source revision/snapshot and create a build task.
7. Select an available Fedora/Linux BUILD NODE with the required ESP-IDF toolchain.
8. Build firmware on that node.
9. Return firmware, logs, toolchain metadata, checksum, and provenance to the Android artifact store.
10. Select the intended physical NODE, verify authenticated identity, firmware compatibility, connectivity, and test permissions.
11. Run only the approved test profile; preserve NODE-local safety and physical interlocks.
12. Collect correlated test results and logs.
13. Present a report with changed files, diff, Git state, build result, artifact location/checksum, device identity, tests executed, skipped tests, and remaining risks.
14. Commit/push only according to the project's configured approval policy.

This is a target capability. It must not be represented as implemented until each stage has code and acceptance evidence.

### Execution roles

- **ThinkPad / Fedora:** preferred primary BUILD NODE for Android/Gradle, ESP-IDF, and other heavyweight builds, subject to current toolchain and resource checks.
- **iMedia / other Fedora machines:** optional service/build nodes after their environments are verified.
- **Android:** coordinator, workspace host, Git client, lightweight tool runner, and optional lightweight build environment. Not the default heavyweight compiler.
- **HARS NODE / ESP32:** target device and local test executor, not a general-purpose build host.

Build results must record source snapshot, toolchain version, build profile, node identity, timestamps, exit status, artifact hashes, and test evidence.

## 6. HARS AI, MCP and tool ownership

Preserve the existing separation between regular HomeDroid AI, Android system MCP, and HARS AI.

The HARS AI agent may orchestrate explicit typed tools:

- **hars.hub.*** — Android-owned workspace, project metadata, storage, task queue, artifact index and orchestration state.
- **hars.git.*** — constrained repository status, diff, fetch, commit and push operations, with policy checks.
- **hars.build.*** — build scheduling, task status, safe cancellation, logs and artifact retrieval.
- **hars.fedora.*** — Fedora host and Gateway-owned diagnostics/build-agent capabilities.
- **hars.node.*** — physical NODE identity, capabilities, readings, diagnostics and approved device operations.
- **hars.network.*** — read-only device inventory/discovery, reachability observations, configured service availability, and observation history; each result includes observer, interface/network context, method, freshness, timestamp, and evidence.

Tool definitions declare owner, execution side, schema/version, side-effect class, permission, and audit requirements. Results report source, target, route, freshness, correlation ID and status.

The existing Fedora Gateway remains authoritative for its HARS tool catalogue and Fedora-owned execution. This direction does not authorize bypassing the Gateway, existing HMAC/nonce validation, Android permission boundaries, or NODE-local safety. It extends the architecture with workspace, Git and build orchestration rather than replacing established boundaries.

## 7. Security and operational requirements

- Use authenticated device identities and encrypted network connections.
- Scope workspace access per project and service identity.
- Do not expose arbitrary shell execution as a general AI tool.
- Use allowlisted build profiles and bounded arguments; build scripts are executable code and require trusted-project policy.
- Keep secrets, signing material, SSH private keys and tokens out of Git, logs, model context and general file listings.
- Require explicit approval for destructive Git operations, configured pushes, firmware flashing, actuator operations, data deletion, and other consequential side effects.
- Keep audit records for task intent, tool, actor, target, policy decision, execution node, result and artifact hashes.
- Validate NODE cryptographic identity separately from IP address, discovery, or a reported HWID.
- Handle Android background execution limits, charging/thermal conditions, storage pressure and app lifecycle; report when a task cannot safely continue.
- Provide independent backups and a recovery path if the phone is unavailable.

## 8. Evolution roadmap

### Phase 0 — Architecture and inventory
- Adopt HARSdroid as the working name for the long-term direction.
- Map existing HomeDroid HARS AI, MCP, Fedora Gateway and HARS-LAB capabilities.
- Document what is implemented, experimental, planned, and unavailable.
- Define the shared Network Intelligence observation contract and map existing Android/Fedora discovery and monitoring capabilities; keep discovery, reachability, and per-service availability separate.
- Keep HomeDroid and HARS-LAB as separate repositories and preserve current working product behavior.

### Phase 1 — Android HARS Hub storage
- Define a managed HARS root and storage quota/health reporting.
- Implement project registration and per-project workspace metadata.
- Add read-only inventory and checksum manifest for shared assets.
- Expose approved per-project SSH/SFTP access without exposing the whole phone.
- Validate Android lifecycle, permissions, backup, and recovery behavior.

### Phase 2 — Git workspace synchronization
- Implement project-aware Git status/fetch and sync state.
- Add safe commit/push policies and conflict handling.
- Add workspace coordination/leases for concurrent operations.
- Test offline, divergent, interrupted, and low-storage scenarios.

### Phase 3 — Remote BUILD NODE
- Define a versioned HARS Build Agent protocol.
- Register and authenticate Fedora build nodes.
- Add capability/toolchain discovery and resource-aware scheduling.
- Implement a read-only/status workflow, then a constrained build workflow.
- Return logs and artifacts with checksums and provenance.

### Phase 4 — End-to-end project workflow
- Integrate project, Git, build and artifact tools into HARS AI/MCP.
- Implement reviewable code-change plans and diffs.
- Add repeatable test profiles and correlated task reporting.
- Prove the HARS-LAB ESP32 workflow with mock tests before controlled real-device tests.

### Phase 5 — Fleet and broader ecosystem
- Add iMedia, Amilo, POS-PC and additional approved nodes as capabilities are verified.
- Integrate HARS Rescue USB assets and deployment profiles.
- Add artifact retention, backup policies, and fleet-wide diagnostics.
- Extend to HomeDroid/Android, Fedora and physical HARS NODE workflows without merging their security boundaries.

### Phase 6 — Product identity decision
- Evaluate whether the mature HARS Hub should become a rebranded HomeDroid release or a clean successor project named HARSdroid.
- Decide based on architecture, upstream licensing/attribution, compatibility, migration cost, package identity and user experience.
- Until then, **HomeDroid remains the current application/repository and HARSdroid remains the evolution target/working name**.

## 9. Initial acceptance criteria

The direction is materially established only when:
- Android can register and report the health of a managed project workspace.
- A project can be safely accessed by an authenticated build node without exposing unrelated phone storage.
- Git sync state is visible and conflicts cannot silently discard work.
- A build request is scheduled to a compatible node and tied to an immutable source snapshot.
- Build artifacts return with checksums and provenance.
- HARS AI orchestrates the workflow through typed, permission-checked tools.
- A hardware test runs only against a verified target identity and approved test profile.
- Failures, unavailable nodes, stale data, skipped tests and incomplete workflows are reported honestly.
- Network inventory distinguishes discovered devices, reachability evidence, and individual service availability; stale observations retain timestamps/provenance, and discovery never grants device-control authority.

## 10. Scope and non-goals

This document records strategic direction. It does **not** claim that Android-hosted project workspaces, automatic Git synchronization, the HARS Build Agent, remote build scheduling, or the complete end-to-end AI workflow are already implemented.

It does not authorize:
- replacing Git with a phone-only file share;
- putting ISO images, SDK archives, build caches, credentials or arbitrary binaries into normal Git history;
- running all compilers on Android;
- granting AI unrestricted shell, filesystem or device access;
- bypassing Fedora Gateway or NODE-local security;
- automatically flashing firmware or operating actuators;
- renaming the current package/repository before a separate migration decision.

## 11. Related architecture

- [HARSdroid Cache Server](HARSDROID-CACHE-SERVER.md)

- [HomeDroid HARS Android Tool Engine](../hars/ANDROID-NODE-TOOL-ENGINE.md)
- [HomeDroid HARS AI architecture and implementation status](../design/homedroid-ai-hars-node.md)
- [HARS-LAB unified tool layer](https://github.com/rafalboruc/HARS-LAB/blob/main/docs/architecture/HARS-UNIFIED-TOOL-LAYER.md)

---

**North-star statement:** HARSdroid is the Android-centered, AI-orchestrated control plane and project hub for a distributed HARS development environment: Android owns the workspace and coordination, Git preserves source history, Fedora/Linux nodes perform suitable builds, and physical HARS NODEs execute verified local tests and operations.
