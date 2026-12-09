#!/usr/bin/env bash
# One check for people and agents alike. Used by .githooks/pre-commit.
# Usage: scripts/verify.sh
set -euo pipefail
cd "$(dirname "$0")/.."

main="fanout-worker/src/main/java/fanout"
failed=0

fail() { echo "FAIL: $1" >&2; failed=1; }

echo "1/3 dependencies point inwards"
if grep -rn "^import fanout\.adapter" "$main/domain" "$main/application"; then
  fail "domain and application must not import an adapter"
fi
if grep -rn "^import fanout\.application" "$main/domain"; then
  fail "domain must not import the application"
fi

echo "2/3 tracked files: plain ASCII, no local paths, no keys"
while IFS= read -r file; do
  [ "$file" = "scripts/verify.sh" ] && continue
  [ -f "$file" ] || continue   # deleted, not staged yet
  if LC_ALL=C grep -n '[^[:print:][:space:]]' "$file"; then
    fail "$file has characters outside ASCII"
  fi
  if grep -nE '/Users/|/home/[a-z]|AKIA[0-9A-Z]{16}|BEGIN [A-Z ]*PRIVATE KEY' "$file"; then
    fail "$file has a local path or a key"
  fi
done < <(git ls-files --cached --others --exclude-standard)

echo "3/3 tests"
(cd fanout-worker && mvn -B -q clean test) || fail "tests"

[ "$failed" -eq 0 ] || exit 1
echo "verify: OK"
