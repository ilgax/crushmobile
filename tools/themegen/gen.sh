#!/usr/bin/env bash
# Regenerate core/theme/.../CrushThemes.kt from a Crush source checkout.
# Usage: tools/themegen/gen.sh <crush-src-dir> [tag]   (tag defaults to the `crush` pin in gradle/libs.versions.toml)
# The checkout is copied to a scratch dir (the generator needs Crush's internal
# packages); the original is never modified.
set -euo pipefail
src="${1:?usage: gen.sh <crush-src-dir> [tag]}"
tag="${2:-v$(sed -n 's/^crush *= *"\(.*\)"/\1/p' "$(dirname "$0")/../../gradle/libs.versions.toml")}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="$root/core/theme/src/main/kotlin/dev/ilgax/crushmobile/theme/CrushThemes.kt"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cp -r "$(cd "$src" && pwd)/." "$tmp/"
rm -rf "$tmp/.git"
mkdir -p "$tmp/internal/themegen"
grep -v '^//go:build ignore' "$here/main.go" > "$tmp/internal/themegen/main.go"
cd "$tmp"
GOTOOLCHAIN="${GOTOOLCHAIN:-auto}" go run ./internal/themegen -out "$out" -tag "$tag"
echo "wrote $out"
