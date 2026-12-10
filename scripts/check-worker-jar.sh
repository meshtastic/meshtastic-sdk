#!/usr/bin/env bash
# Fails unless the storage-sqldelight-web-worker jar holds both worker scripts at its root, byte for byte as that
# module's resources/ has them. The jar is all the module publishes, and no build step reads it.
#
#   scripts/check-worker-jar.sh [<jar>]
#
# Without an argument it checks the jar `./kotlin build` writes.
set -euo pipefail
cd "$(dirname "$0")/.."

module=storage-sqldelight-web-worker
jar=${1:-build/tasks/_${module}_jarJvm/${module}-jvm.jar}
[ -f "$jar" ] || { echo "::error::no jar at $jar" >&2; exit 1; }
for name in sqlite-opfs.worker.mjs sqlite-opfs-worker-core.mjs; do
  script=$module/resources/$name
  [ -f "$script" ] || { echo "::error::no $script" >&2; exit 1; }
  unzip -p "$jar" "$name" 2>/dev/null | cmp -s - "$script" ||
    { echo "::error::$jar does not hold $name as $script has it" >&2; exit 1; }
done
echo "ok   $jar holds both worker scripts"
