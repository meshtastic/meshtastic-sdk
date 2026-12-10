#!/usr/bin/env bash
# Compiles what `./kotlin check abi` reads and nothing more: the JVM and Android jars and the klib of every target,
# for each module with an api/ directory. `./kotlin build` makes the same files, and also links every native test
# binary and the sample apps' frameworks, which the check never opens.
#
#   scripts/abi-klibs.sh && ./kotlin check abi
#
# The task names are the ones the abi plugin reads the outputs of (plugins/abi/plugin.yaml).
set -euo pipefail
cd "$(dirname "$0")/.."

modules=()
for dir in */api; do
  [ -d "$dir" ] && modules+=("${dir%/api}")
done
[ "${#modules[@]}" -gt 0 ] || { echo "::error::no module has an api/ directory" >&2; exit 1; }

names=$(IFS='|'; echo "${modules[*]}")
all=$(./kotlin show tasks)
tasks=()
while IFS= read -r task; do
  tasks+=("$task")
done < <(grep -oE "^task :($names):(jarJvm|jarAndroidDebug|compile(Js|WasmJs|(Ios|Macos|Tvos|Watchos|Linux|Mingw)[A-Za-z0-9]*Debug)) " <<<"$all" |
  sed -e 's/^task //' -e 's/ $//' | grep -v 'TestDebug$' | sort -u)

list=$(printf '%s\n' "${tasks[@]}")
for module in "${modules[@]}"; do
  grep -q "^:$module:" <<<"$list" || { echo "::error::no compile task found for $module" >&2; exit 1; }
done

echo "compiling ${#tasks[@]} tasks for ${#modules[@]} modules"
./kotlin task "${tasks[@]}"
