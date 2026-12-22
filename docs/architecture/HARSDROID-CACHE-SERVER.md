# HARSdroid Cache Server

Status: **accepted architectural proposal / planned module; not implemented**
Working module name: **HARS Cache**
Primary control plane: **HomeDroid / HARSdroid**
Initial proxy candidate: **Squid Proxy Cache**

## 1. Purpose

HARS Cache is a shared network cache service for the HARS environment. Its purpose is to reduce repeated downloads, improve access to commonly requested resources, and make selected package and project resources available efficiently to authorized machines on the local HARS network.

HomeDroid/HARSdroid provides the user-facing control plane: service status, configuration, client policy, storage usage, cache statistics, and maintenance actions. The cache engine is a separately managed service with an explicit execution host and lifecycle.

This is a planned module. It must not be presented as an installed or operational service until an implementation, supported host, security policy, and acceptance tests exist.

## 2. Scope and components

### 2.1 HTTP proxy cache — Squid

Squid is the initial candidate for an HTTP proxy/cache service. Expected capabilities include:

- explicit proxy service for configured HARS clients;
- caching of eligible HTTP responses according to origin cache headers and local policy;
- configurable cache size, storage location, object limits, and retention;
- per-client access policy and network allowlists;
- statistics for requests, cache hits/misses, bytes served, and storage usage;
- controlled purge/invalidation and service diagnostics.

Squid must not be described as a universal HTTPS content cache. With ordinary HTTPS proxying via CONNECT, Squid generally tunnels encrypted traffic and cannot cache the encrypted response body. TLS interception (often called SSL Bump) is a separate, security-sensitive design requiring managed client trust and explicit consent; it is **not** part of the default proposal and must not be enabled implicitly.

### 2.2 Fedora package and repository cache

Fedora package distribution needs a dedicated design rather than assuming that Squid alone will cache DNF traffic. DNF commonly accesses repository metadata and RPM packages over HTTPS; a normal CONNECT tunnel does not make those payloads cacheable by Squid.

Candidate approaches to evaluate:

- a controlled local Fedora repository mirror populated with tools such as `dnf reposync`;
- a dedicated repository/content management service such as Pulp, if its resource requirements and operational complexity are justified;
- an explicitly configured caching proxy only for repository endpoints and protocols that support correct shared caching.

The selected solution must preserve repository metadata/signature validation, repository identity, package checksums, and update freshness. Clients must be able to fall back to their configured upstream repositories when the cache host is unavailable, according to policy.

### 2.3 Shared HARS resources

The module may later manage caching or distribution of approved common resources, for example:

- SDK and toolchain archives;
- development dependencies and source archives;
- selected container/base images, if a compatible registry cache is introduced;
- frequently requested project assets that are explicitly designated as cacheable.

Build outputs, secrets, signing keys, private user data, and arbitrary project working directories are not automatically cache content. Git remains the source-history mechanism; HARS Cache is not a replacement for Git or the managed project workspace.

## 3. Placement and service ownership

The Android application is the control plane, not automatically the cache execution host.

Squid and repository-mirroring services are Linux server workloads. The architecture must allow HARSdroid to manage a compatible HARS service host (for example a Fedora machine or a future supported HomeDroid runtime) through an authenticated, versioned service interface. Running a full proxy/cache engine directly on Android is an optional feasibility investigation, not an assumption: Android background execution, storage, battery, networking, port binding, and lifecycle constraints must be validated first.

The module must identify separately:

- **Control plane:** HomeDroid/HARSdroid UI, configuration, policy, health and orchestration.
- **Cache engine:** Squid or selected repository cache/mirror running on a declared host.
- **Storage:** dedicated cache/mirror storage with capacity and retention policy.
- **Clients:** explicitly enrolled or allowed HARS machines and applications.
- **Upstream sources:** configured Internet origins or trusted repository sources.

A cache host going offline must not silently break the network. Clients need a documented direct-upstream fallback or a clear unavailable state.

## 4. Network integration

HARS Cache integrates with the planned HomeDroid network-management module but remains a separate service.

Expected controls:

- select the LAN interface/address on which the service listens;
- bind only to intended HARS networks;
- define allowed client subnets or enrolled client identities;
- define upstream proxy and repository sources;
- inspect active clients and current transfer statistics;
- enable/disable service access without silently changing unrelated routing or firewall configuration.

The default policy is LAN-only and deny-by-default for unapproved clients. The proxy must not become an open proxy reachable from the Internet or unrelated networks. Configuration changes require explicit authorization and must be auditable.

Network discovery does not grant a device permission to use the cache. Client access is based on explicit policy, not merely on seeing an IP or MAC address.

## 5. HomeDroid / HARSdroid UI

Proposed module page: **HARS Cache**.

### Overview

- engine state: ONLINE, OFFLINE, STALE, UNKNOWN, or UNAVAILABLE;
- execution host and service version;
- cache/mirror storage used and available;
- request rate, hit/miss ratio, bytes served, and upstream traffic;
- last health check and last successful synchronization.

### Management

- start, stop, and restart, subject to host capability and authorization;
- configure cache size, storage path, retention and object limits;
- configure allowed clients and source repositories;
- inspect cache and repository synchronization jobs;
- purge selected entries or perform a controlled full purge;
- view logs and diagnostic results.

The UI must distinguish configured values from observed runtime state. A requested service restart is not reported as successful until the host confirms it.

## 6. Security, privacy and integrity

- Authenticate the cache host and management channel; use encrypted transport.
- Restrict proxy access to explicitly configured client networks or identities.
- Do not expose an open proxy or unrestricted administrative endpoint.
- Do not log credentials, authorization headers, private URLs, or sensitive query data unnecessarily.
- Define log retention and make privacy-relevant logging visible to the administrator.
- Preserve upstream cache-control semantics and repository signature/checksum verification.
- Do not intercept TLS by default. Any future TLS interception requires a separate threat model, explicit administrator opt-in, managed trust distribution, and clear client disclosure.
- Treat cached content as untrusted input; do not execute cached files automatically.
- Protect cache storage from unbounded growth and provide disk-pressure alarms.
- Audit policy changes, service lifecycle operations, cache purges, and repository synchronization.

## 7. Operational states and failure behavior

The module should use the shared HARS state vocabulary: `ONLINE`, `OFFLINE`, `STALE`, `UNKNOWN`, and `UNAVAILABLE`.

It must report independently:

- control-plane connectivity to the cache host;
- proxy process health;
- repository mirror synchronization state;
- storage health/capacity;
- client reachability and request outcomes.

A healthy host does not prove that Squid is running; a running Squid process does not prove that repository synchronization is current. Stale statistics must retain their observation timestamp. When the cache is unavailable, clients should follow the configured fallback policy rather than treating stale cache data as current.

## 8. Proposed implementation phases

1. **Inventory and requirements:** identify HARS client machines, network topology, storage budget, traffic types, and which resources are worth caching.
2. **Linux proof of concept:** deploy Squid on a supported Fedora host; validate explicit proxy behavior, allowlists, storage limits, statistics, and fail-open/fail-closed policy.
3. **Fedora repository proof of concept:** separately evaluate `dnf reposync` and/or Pulp; validate metadata freshness, GPG signatures, checksums, client configuration, and upstream fallback.
4. **HARS service contract:** define versioned health, configuration, statistics, lifecycle, purge, and synchronization APIs with authentication and audit.
5. **HARSdroid UI:** add the HARS Cache page and read-only monitoring first; add authorized management actions after the service contract is stable.
6. **LAN pilot:** enroll selected HARS clients, measure hit rate and bandwidth/storage savings, and test cache-host outage and recovery.
7. **Production policy:** define backup/rebuild strategy, retention, upgrades, monitoring, and supported cache-host placement.

## 9. Initial acceptance criteria

- The cache engine runs only on a declared, supported host.
- Only explicitly authorized HARS clients can use the proxy.
- The proxy is not reachable as an open proxy from untrusted networks.
- HTTP cache behavior and HTTPS CONNECT limitations are documented and tested.
- Fedora repository caching is validated independently from generic Squid caching.
- Repository metadata, signatures, and package checksums remain verifiable.
- Cache storage limits, retention, purge, and disk-pressure behavior are tested.
- HARSdroid distinguishes configured state from observed service health and stale statistics.
- Cache-host failure has a tested client fallback or a clearly reported unavailable state.
- Service operations and policy changes are authenticated and auditable.

## 10. Non-goals and explicit exclusions

This proposal does not authorize or claim:

- that Squid is already installed or running on HomeDroid;
- that HTTPS response bodies are cached by ordinary CONNECT proxying;
- TLS interception or installation of a private CA on client devices;
- unrestricted proxy access from the Internet;
- replacing Fedora repository signature/checksum verification;
- replacing Git, project storage, backups, or artifact management;
- automatically routing all phone or LAN traffic through the cache.

---

**Module intent:** HARS Cache gives the HARS ecosystem a centrally managed, policy-controlled caching and repository-distribution capability, with HomeDroid/HARSdroid as its control plane and a separately verified service host as its execution layer.
