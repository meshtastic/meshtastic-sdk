#!/usr/bin/env bash
# Sets the version every published module carries, in the four places that hold it: VERSION, the publishing block
# of published.module-template.yaml, bom/pom.xml, and SDK_VERSION in core, which the ClientHello reports.
#
#   scripts/set-version.sh <version>
set -euo pipefail

[ $# -eq 1 ] || { echo "usage: scripts/set-version.sh <version>" >&2; exit 2; }
version=$1
root=$(cd "$(dirname "$0")/.." && pwd)
old=$(tr -d '[:space:]' < "$root/VERSION")

template=$root/published.module-template.yaml
awk -v v="$version" '/^  publishing:/ { p = 1 } p && /^    version:/ { $0 = "    version: " v; p = 0; n++ } 1; END { exit n != 1 }' \
  "$template" > "$template.tmp" || { rm -f "$template.tmp"; echo "no publishing version in $template" >&2; exit 1; }
mv "$template.tmp" "$template"

# The BOM pins itself and each module at the one version, so every <version> in it moves.
pom=$root/bom/pom.xml
awk -v old="<version>$old</version>" -v new="<version>$version</version>" '
  { i = index($0, old); if (i) { $0 = substr($0, 1, i - 1) new substr($0, i + length(old)); n++ } } 1
  END { exit n == 0 }' "$pom" > "$pom.tmp" || { rm -f "$pom.tmp"; echo "no <version>$old</version> in $pom" >&2; exit 1; }
mv "$pom.tmp" "$pom"
if awk -v want="<version>$version</version>" '/<version>/ && !index($0, want) { other = 1 } END { exit !other }' "$pom"; then
  echo "$pom still holds a version other than $version" >&2
  exit 1
fi

# The ClientHello carries a snapshot as <tag>+g<sha> (design#195), not its Maven name, which runs past the field.
if [[ $version =~ ^([0-9]+\.[0-9]+\.[0-9]+)(-b-[0-9A-Za-z-]+)?\.[0-9]+-(g[0-9a-f]+)-SNAPSHOT$ ]]; then
  hello_version="${BASH_REMATCH[1]}+${BASH_REMATCH[3]}"
else
  hello_version=$version
fi
kt=$root/core/src/org/meshtastic/sdk/internal/SdkVersion.kt
awk -v v="$hello_version" '/^internal const val SDK_VERSION: String = / { $0 = "internal const val SDK_VERSION: String = \"" v "\""; n++ } 1
  END { exit n != 1 }' "$kt" > "$kt.tmp" || { rm -f "$kt.tmp"; echo "no SDK_VERSION in $kt" >&2; exit 1; }
mv "$kt.tmp" "$kt"

printf '%s\n' "$version" > "$root/VERSION"
echo "version $version"
