#!/bin/bash
# ktlint-added-lines.sh BASE   Fails on a ktlint finding on a line that was added or moved since BASE (a commit or branch):
#   bash scripts/ktlint-added-lines.sh origin/main
# Findings on every other line are left alone, so the tree needs no format pass and no ktlint baseline. A new file is seen once
# git knows it (git add -N). ktlint runs through Gradle; reviewdog, which does the filtering, is downloaded and checked here.
set -euo pipefail
base=${1:?usage: ktlint-added-lines.sh BASE}
reviewdog_version=0.21.3
reviewdog_sha256=7029c2faf54e1237454cae8f1adf876c965b3d13d054f1a392206459091af4a1 # reviewdog_${reviewdog_version}_Linux_x86_64.tar.gz
cd "$(dirname "$(readlink -f "$0")")/.."
git rev-parse --verify --quiet "$base^{commit}" >/dev/null || { echo "no commit $base" >&2; exit 2; }

work=$(mktemp -d "${TMPDIR:-/tmp}/ktlint-added.XXXXXX")
exec 8<"$work"
flock -n 8
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT TERM HUP

curl -sSfL --retry 3 -o "$work/reviewdog.tar.gz" \
    "https://github.com/reviewdog/reviewdog/releases/download/v$reviewdog_version/reviewdog_${reviewdog_version}_Linux_x86_64.tar.gz"
echo "$reviewdog_sha256  $work/reviewdog.tar.gz" | sha256sum --check --quiet
tar -xzf "$work/reviewdog.tar.gz" -C "$work" reviewdog

# ktlint exits 1 on any finding in the tree, so its exit says nothing here; a report that is missing or cut short does
report=build/reports/ktlint.xml
rm -f -- "$report"
./gradlew --no-daemon --console=plain --quiet ktlint >"$work/gradle.log" 2>&1 || true
if ! grep -q '</checkstyle>' "$report" 2>/dev/null; then
    echo "ktlint wrote no complete report" >&2
    tail -n 30 "$work/gradle.log" >&2
    exit 2
fi

"$work/reviewdog" -f=checkstyle -name=ktlint -reporter=local -filter-mode=added -fail-level=any \
    -diff="git diff --no-ext-diff --no-color --src-prefix=a/ --dst-prefix=b/ --merge-base $base" <"$report"
echo "ktlint: no finding on an added or moved line since $base"
