#!/usr/bin/env bash
set -euo pipefail

# A release whose paid features cannot be bought would lock every user out of
# going live, so release builds need the Polar settings in
# src-tauri/src/license.rs. (Debug builds keep every feature unless SMD_LICENSE_LOCKED=1.)

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
FILE="$ROOT_DIR/src-tauri/src/license.rs"

missing=()
UUID='[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
grep -Eq "^pub const POLAR_ORGANIZATION_ID: &str = \"$UUID\";" "$FILE" || missing+=(POLAR_ORGANIZATION_ID)
grep -Eq "^pub const POLAR_BENEFIT_ID: &str = \"$UUID\";" "$FILE" || missing+=(POLAR_BENEFIT_ID)
grep -Ezq "pub const CHECKOUT_URL: &str =[[:space:]]*\"https://[^\"]+\";" "$FILE" || missing+=(CHECKOUT_URL)
grep -Eq '^pub const CUSTOMER_PORTAL_URL: &str = "https://[^"]+";' "$FILE" || missing+=(CUSTOMER_PORTAL_URL)

if [ "${#missing[@]}" -gt 0 ]; then
  printf 'error: %s not set in %s\n' "${missing[*]}" "$FILE" >&2
  echo "Fill them from the Polar dashboard (see the comments next to them) before building a release." >&2
  exit 1
fi
echo "licence config: ok"
