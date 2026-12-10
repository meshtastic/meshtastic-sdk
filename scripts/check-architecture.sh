#!/usr/bin/env bash
# Architecture rules no compiler or linter sees. Run from the repo root; CI runs it on every push.
#
#   ADR-008  core depends on no other module of this project (its tests may use //testing).
#   ADR-002  the engine's files import no lock: the actor owns all engine state.
#   layout   no Gradle-era source directory (src/commonMain, src/jvmTest, ...), which the Toolchain would not compile.
set -euo pipefail
cd "$(dirname "$0")/.."

fail=0
report() { echo "::error::$*"; fail=1; }

# module.yaml and every template it applies, transitively. `//x` is a path from the repo root.
build_files() {
  local file=$1 applied
  [ -f "$file" ] || { report "$file is missing"; return; }
  echo "$file"
  awk '/^apply:/ { on = 1; next } /^[^ #-]/ { on = 0 } on && /^[[:space:]]*-/ { sub(/^[[:space:]]*-[[:space:]]*/, ""); print }' "$file" |
    while IFS= read -r applied; do
      case $applied in
        //*) build_files "${applied#//}" ;;
        *) build_files "$(dirname "$file")/$applied" ;;
      esac
    done
}

# ADR-008: a module reference under any `dependencies` key of core, qualified or not. `test-dependencies` is allowed.
while IFS= read -r file; do
  found=$(awk '
    /^[^ #-]/ { on = ($0 ~ /^dependencies(@[^:]*)?:/) }
    on && /^[[:space:]]*-[[:space:]]*(\/\/|\.\.?\/)/ { print FILENAME ":" FNR ": " $0 }
  ' "$file")
  [ -z "$found" ] || report "ADR-008: core must not depend on another module of this project:"$'\n'"$found"
done < <(build_files core/module.yaml)

# ADR-002: docs/architecture/engine-actor.md names the files the actor runs.
engine=(
  core/src/org/meshtastic/sdk/internal/MeshEngine.kt
  core/src/org/meshtastic/sdk/internal/EngineMessage.kt
  core/src/org/meshtastic/sdk/internal/MeshState.kt
  core/src/org/meshtastic/sdk/internal/CommandDispatcher.kt
  core/src/org/meshtastic/sdk/WireCodec.kt
)
# The one import the detekt baseline carried before this script took the rule over: `lockdownWriteMutex`.
known='core/src/org/meshtastic/sdk/internal/MeshEngine.kt:import kotlinx.coroutines.sync.Mutex'
for file in "${engine[@]}"; do
  [ -f "$file" ] || { report "ADR-002: $file moved; update scripts/check-architecture.sh"; continue; }
  found=$(grep -HE '^[[:space:]]*import[[:space:]]+(kotlinx\.coroutines\.sync\.(Mutex|Semaphore|\*)|java\.util\.concurrent\.locks\.(ReentrantLock|\*))([^A-Za-z0-9_.]|$)' "$file" | grep -vxF "$known" || true)
  [ -z "$found" ] || report "ADR-002: no locks in the engine:"$'\n'"$found"
done

# Layout: sources live in src, src@<platform>, test and test@<platform>.
stale=$(find . -type d \( -path ./build -o -path ./.git -o -name node_modules \) -prune -o \
  -type d -path '*/src/*' \( -name '*Main' -o -name '*Test' \) -print)
[ -z "$stale" ] || report "Gradle-layout source directories the Toolchain does not compile:"$'\n'"$stale"

[ "$fail" = 0 ] && echo "architecture rules hold (ADR-008, ADR-002, layout)"
exit "$fail"
