#!/usr/bin/env bash
# Manual mutation run for the MCP trust boundary (old-coder gauntlet; the build has no PIT).
#
#   openspec/changes/archive/2026-12-15-skills-over-mcp/mutation/run.sh [list]   # default: mutants.txt
#
# Each line of the list names a patch and the tests that must fail with it applied. The run fails
# closed: a dirty tree, a patch that does not apply, a build that fails before any test reports, or a
# tree not clean after the patch is reversed stops it with exit 2; a surviving mutant makes it exit 1.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cd "$(git -C "$here" rev-parse --show-toplevel)"
list="$here/${1:-mutants.txt}"
logs="target/mutation"
mkdir -p "$logs"
if ! git diff --quiet HEAD -- src; then
  echo "ERROR: src has uncommitted changes; mutants apply to HEAD only" >&2
  exit 2
fi
killed=0
survived=0
total=0
while IFS='|' read -r patch tests; do
  [[ -z "$patch" || "$patch" == \#* ]] && continue
  total=$((total + 1))
  git apply --check "$here/$patch" || { echo "ERROR: $patch does not apply" >&2; exit 2; }
  git apply "$here/$patch"
  rm -rf target/surefire-reports
  set +e
  ./mvnw test -Dtest="$tests" -Dsurefire.failIfNoSpecifiedTests=false \
    -Dskip.pnpm -Dskip.installnodepnpm -Dskip.ui.verify=true \
    -Dspotless.check.skip=true -Dcheckstyle.skip=true >"$logs/${patch%.patch}.log" 2>&1
  status=$?
  set -e
  git apply -R "$here/$patch"
  if ! git diff --quiet HEAD -- src; then
    echo "ERROR: reversing $patch left src changed" >&2
    exit 2
  fi
  reports=$(ls target/surefire-reports/*.txt 2>/dev/null | wc -l)
  if [[ "$reports" -eq 0 ]]; then
    echo "ERROR: $patch: no test ran (build failed before tests, exit $status); see $logs/${patch%.patch}.log" >&2
    exit 2
  fi
  if grep -Eq "Tests run: [0-9]+, (Failures: [1-9]|Failures: 0, Errors: [1-9])" target/surefire-reports/*.txt; then
    echo "KILLED   $patch  ($tests)"
    killed=$((killed + 1))
  elif [[ "$status" -eq 0 ]]; then
    echo "SURVIVED $patch  ($tests)"
    survived=$((survived + 1))
  else
    echo "ERROR: $patch: build failed (exit $status) with no test failure; see $logs/${patch%.patch}.log" >&2
    exit 2
  fi
done <"$list"
echo "mutants: $total, killed: $killed, survived: $survived"
[[ "$total" -gt 0 && "$survived" -eq 0 ]]
