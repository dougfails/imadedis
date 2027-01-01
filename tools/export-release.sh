#!/usr/bin/env bash
# Refreshes the public copy of IMadeDis from this working copy's last commit.
#
#   tools/export-release.sh [folder]        (default ~/Projects/IMadeDis-release)
#
# Exports what is committed (not uncommitted edits), minus the private working notes (CLAUDE.md)
# and the debug-only art (app/src/debug/assets: the original Slot / Markus / Fragile art and the
# Wikipedia console pictures, which may not be redistributed). Then it searches the result for
# private things and stops, changing nothing, if it finds any:
#   - the patterns in ~/.config/imadedis-release/private-patterns.txt (IMADEDIS_PRIVATE moves it;
#     kept outside the repository because the list itself is private),
#   - the ScreenScraper developer login from local.properties (looked for, never printed),
#   - Tailscale addresses, home folder paths and private key blocks.
# The public folder is its own git repository; this script stages the changes there and leaves the
# commit (and the push) to you.
set -euo pipefail
SRC="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${1:-$HOME/Projects/IMadeDis-release}"
PATTERNS="${IMADEDIS_PRIVATE:-$HOME/.config/imadedis-release/private-patterns.txt}"

case "$DEST" in "$SRC"|"$SRC"/*) echo "The public folder must be outside $SRC."; exit 1;; esac
if [ -n "$(git -C "$SRC" status --porcelain --untracked-files=no)" ]; then
    echo "Note: uncommitted changes in $SRC are not exported (only the last commit is)."
fi

STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT
git -C "$SRC" archive --format=tar HEAD -- . ':(exclude)CLAUDE.md' ':(exclude)app/src/debug/assets' | tar -x -C "$STAGE"

# ---- the search
found=0
report() { echo "PRIVATE: $1"; found=1; }
if [ -f "$PATTERNS" ]; then
    pats="$(grep -v -E '^\s*(#|$)' "$PATTERNS" || true)"
    if [ -n "$pats" ]; then
        while IFS= read -r hit; do report "$hit"; done < <(grep -rInE -f <(printf '%s\n' "$pats") "$STAGE" | sed "s#^$STAGE/##" | cut -c1-200)
    fi
else
    echo "Warning: no pattern list at $PATTERNS; only the built-in checks run."
fi
# ScreenScraper developer login: file names only, the values are never shown
for key in screenscraper.devid screenscraper.devpassword; do
    v="$(grep -s "^$key=" "$SRC/local.properties" | cut -d= -f2- || true)"
    [ -n "$v" ] || continue
    while IFS= read -r f; do report "$key value in ${f#$STAGE/}"; done < <(grep -rIlF -- "$v" "$STAGE" || true)
done
# built-in: Tailscale (CGNAT) addresses (not the range's own 100.64.0.0), home folders, private keys
while IFS= read -r hit; do report "$hit"; done < <(grep -rInE \
    -e '\b100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.[0-9]{1,3}\.[0-9]{1,3}\b' \
    -e '/home/[a-z_][a-z0-9_-]*/' \
    -e '-----BEGIN [A-Z ]*PRIVATE KEY-----' "$STAGE" | grep -v -F '100.64.0.0' | sed "s#^$STAGE/##" | cut -c1-200)
# key stores and local settings must not be there at all
while IFS= read -r f; do report "file ${f#$STAGE/}"; done < <(find "$STAGE" \( -name '*.jks' -o -name '*.keystore' -o -name 'local.properties' -o -name '.env' \) -print)

if [ "$found" = 1 ]; then echo; echo "Nothing exported. Fix the lines above in $SRC, commit, and run again."; exit 1; fi

# ---- the copy
mkdir -p "$DEST"
[ -d "$DEST/.git" ] || git -C "$DEST" init -q -b main
rsync -a --delete --exclude=.git "$STAGE"/ "$DEST"/
git -C "$DEST" add -A
echo "Exported $(git -C "$SRC" rev-parse --short HEAD) to $DEST ($(git -C "$DEST" ls-files | wc -l) files)."
git -C "$DEST" status --short | awk '{print $1}' | sort | uniq -c | sed 's/^/  /'
echo "Review it, then commit and push from $DEST with your GitHub name and e-mail."
