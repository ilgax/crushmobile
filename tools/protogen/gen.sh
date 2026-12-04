#!/usr/bin/env bash
# Regenerate core/api/.../model/Proto.kt from a Crush source checkout.
# Usage: tools/protogen/gen.sh <crush-src-dir> [tag]   (tag defaults to v0.105.0)
set -euo pipefail
src="${1:?usage: gen.sh <crush-src-dir> [tag]}"
tag="${2:-v0.105.0}"
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="$root/core/api/src/main/kotlin/dev/ilgax/crushmobile/api/model/Proto.kt"
cd "$here"
GOTOOLCHAIN="${GOTOOLCHAIN:-auto}" go run . -src "$(cd "$src" && pwd)" -out "$out" -tag "$tag"
echo "wrote $out"
