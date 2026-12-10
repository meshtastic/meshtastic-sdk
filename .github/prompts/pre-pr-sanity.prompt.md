---
name: pre-pr-sanity
description: Final pre-PR compliance and quality sweep
mode: ask
---

Run a pre-PR quality sweep for this repository.

Checklist:
1. Confirm scope is minimal and aligned to task.
2. Confirm module boundary compliance from docs/architecture/module-graph.md.
3. Confirm public API shape and compatibility workflow:
   - `./kotlin check abi` passes
   - `./kotlin do updateAbi` included only for intentional API change
4. Confirm architecture rules and lint:
   - scripts/check-architecture.sh
   - `./kotlin check detekt`
   - `./kotlin check lint`
5. Confirm behavior-changing code has tests.
6. Confirm docs updates for protocol, API, or contributor workflow changes.
7. Confirm DCO signoff requirement is visible to author.
8. Provide a merge readiness verdict with blocking and non-blocking items.

Prefer targeted commands while iterating, then run `./kotlin check lint detekt sqldelight`, `scripts/check-architecture.sh` and the tests before final recommendation.
