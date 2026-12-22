# HomeDroid — HARS ecosystem integration baseline

**Audit date:** 2026-12-22  
**Status:** implementation snapshot + proposed integration mapping

## Responsibility
HomeDroid is an independent Android home-server application with a HARS client/AI participant integration. It is a mobile participant and client, not the central HARS human identity authority and not a physical HARS NODE.

## Observed HARS integration
- HarsAi owns the Android HARS assistant surface and attaches to the existing MCP/tool client.
- Fedora/HARS-LAB owns the HARS tool catalog, schemas, validation and execution. Android fetches the catalog and forwards signed invocations; Android does not create raw HLNK frames or transmit CAN/Wi-Fi operational commands directly.
- HarsLabCore constrains the HARS-LAB endpoint paths and diagnostic routes; it is not intended to become a general URL fetcher.
- HAI1 provides an HMAC-authenticated Android AI heartbeat using the paired Android AI secret, timestamp and nonce/replay checks.
- HDS1 UDP/4212 is discovery only. The Android discovery code treats beacons as untrusted locators and uses the existing HAI1 exchange to authenticate a candidate.
- Android device ID, HAI1 pairing secret and human HARS account are different identities/credentials.

## Contract mapping
- HomeDroid is an Android AI participant/client in the shared participant model.
- HAI1 remains purpose-bound to the Android AI participant. Never reuse its pairing secret as a human HARS password, NODE key, Cockpit session or generic coordinator credential.
- HDS1 candidate addresses remain untrusted until authenticated and validated.
- HARS actions must pass through the Fedora/HARS tool broker and its allowlisted schemas, then through the HARS authorization/delegation chain and final NODE enforcement where applicable.
- AI output is advisory; it cannot grant authority, change resource ownership or bypass operator confirmation.
- Keep read-only observation separate from diagnostic POSTs and future state-changing operations.

## Integration risks and open work
1. Keep endpoint allowlists fixed and bounded; do not allow model/tool arguments to become arbitrary URL fetches.
2. Define Android participant enrollment, pairing reset, key rotation/revocation and device replacement.
3. Align HAI1 and HDS1 lifecycle with the shared communication contract without conflating discovery with trust.
4. Define central human principal/session support separately from Android AI participant authentication.
5. Define delegated task scopes, expiry, audit correlation and behavior when Fedora/HARS-LAB is unavailable.
6. Verify that every tool operation has an explicit risk class, target resource, authorization check and result semantics.

## Verification boundary
Selected HomeDroid HARS source and the HARS acceptance workflow were inspected. No Android build, live Fedora pairing, HAI1 packet exchange or end-to-end acceptance workflow was run in this audit.

## Change-impact analysis requirements
HomeDroid is not a direct CAN transport client. A NODE CAN timing change should normally have no Android implementation impact. Reassess only if LAB changes a versioned tool/API schema, diagnostic payload, status semantics or task lifecycle consumed by HomeDroid. Android must continue to invoke bounded broker tools rather than constructing raw CAN or HLNK operational traffic.

For any claimed impact, cite the exact LAB tool/schema/API and Android consumer. Record whether the change is none, display-only, schema-compatible or requires coordinated client/server rollout. Include Android tests only when an actual consumed contract changes.
