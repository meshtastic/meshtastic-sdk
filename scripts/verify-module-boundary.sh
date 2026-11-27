#!/bin/sh
# ADR-008: core lists no project module under dependencies or dependencies@<platform>.
# Its only project dependency is //testing, under test-dependencies.
set -eu
cd "$(dirname "$0")/.."
bad=$(yq '[.dependencies, .["dependencies@android"], .["dependencies@jvm"], .["dependencies@ios"], .["dependencies@js"], .["dependencies@wasmJs"]] | .[] | select(. != null) | .[] | (if tag == "!!str" then . else (keys | .[0]) end) | select(test("^//"))' core/module.yaml)
if [ -n "$bad" ]; then echo "ADR-008 violation: core main depends on: $bad" >&2; exit 1; fi
echo "ADR-008 ok: core has no project dependency in main"
