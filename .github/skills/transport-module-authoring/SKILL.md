---
name: transport-module-authoring
description: Use when implementing a new transport module or making non-trivial transport behavior changes without violating module and engine architecture.
---

# Transport Module Authoring

Use this skill when implementing a new transport module or making non-trivial transport behavior changes.

## Goals
- Add transport capabilities without violating module and engine architecture.
- Keep wire behavior compatible with protocol and handshake requirements.
- Ensure failure mapping and lifecycle semantics remain predictable.

## Required Context
- AGENTS.md
- docs/protocol.md
- docs/architecture/module-graph.md
- docs/architecture/engine-actor.md
- docs/architecture/transport-comparison.md
- docs/decisions/002-architecture.md
- docs/decisions/006-multi-module-rationale.md
- docs/error-taxonomy.md
- The `RadioTransport` KDoc in core/src/org/meshtastic/sdk/Transport.kt

## Guardrails
- :core must not gain transport implementation dependencies; `scripts/check-architecture.sh` fails if :core declares any project dependency.
- Transport modules depend on :core only; the wire types arrive transitively through it.
- Preserve FIFO semantics for outbound frames.
- Pre-handshake bytes must not leak into ready session state.
- Keep reconnect and error behavior aligned with taxonomy and connection-state semantics.

## New module checklist
- Create `<module>/module.yaml` with `product: kmp/lib`, its `platforms`, and `apply` of `//library.module-template.yaml` and `//tests.module-template.yaml`, and list the module in `project.yaml`.
- Implement `RadioTransport`: `frames()` is cold with one collector, `disconnect()` is idempotent and tolerated at any point, and `state` reports `TransportState.Error(recoverable)`, which decides whether auto-reconnect retries.
- Add a `Module.md`, add the module to `bom/pom.xml`, the module lists in `.github/workflows/release.yml` and `scripts/bom-bundle.sh`, and a per-module JVM test step in `.github/workflows/ci.yml`, and commit its ABI dump with `./kotlin do updateAbi`.
- Update docs/architecture/module-graph.md and transport-comparison.md.

## Workflow
1. Capture expected transport lifecycle and framing model.
2. Map lifecycle to RadioTransport contract methods and events.
3. Implement minimal adapter and conversion logic.
4. Add tests for connection lifecycle, send ordering, receive parsing, and error translation.
5. Verify cross-platform assumptions for target matrix.
6. Update docs when transport behavior changes observable contracts.

## Validation Commands
- ./kotlin test -p jvm
- ./kotlin check lint detekt sqldelight
- scripts/check-architecture.sh

## Deliverable
- Changed files summary
- Contract compatibility verification
- Tests run and outcomes
- Remaining transport-specific risks
