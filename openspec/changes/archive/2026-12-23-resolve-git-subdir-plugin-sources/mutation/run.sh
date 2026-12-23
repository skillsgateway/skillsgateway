#!/bin/bash
# Applies each mutation patch, runs the named tests, records KILLED (tests failed) or SURVIVED, reverts.
# Fails closed: a patch that does not apply or revert, a build that cannot compile or run, a run whose
# only failures are errors (an exception, not an assertion: a fixture or the machine, not the mutant),
# a failing control, or a tree not restored stops the run with a nonzero exit; none of them is ever
# counted as a kill. A kill needs at least one failed assertion, and every test that errored (threw
# rather than failed an assertion) must match the pattern expected-errors.tsv gives for that mutant:
# an error the mutant is known to cause, never an unexplained one.
# grep -a throughout: a refused path with a control character puts that byte in the test log.
# Logs go to a directory of this invocation's own, so two runs cannot read each other's.
# Uses the caller's JAVA_HOME and PATH; set MVN to use a Maven other than the wrapper.
set -u
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd) || exit 2
ROOT=$(git -C "$HERE" rev-parse --show-toplevel) || exit 2
cd "$ROOT" || exit 2
MVN=${MVN:-./mvnw}
TESTS='PluginSourceTests,ExternalSourceAdmissionTests,SnapshotClosureDigestTests,ManifestRewriterTests,GitSubdirResolutionTests'
LOGS=$(mktemp -d) || exit 2
active=''
restore() {
  if [ -n "$active" ]; then
    git apply -R "$active" || { echo "COULD NOT REVERT $active"; exit 3; }
    active=''
  fi
  git diff --quiet src || { echo "TREE NOT RESTORED"; exit 3; }
}
trap 'restore' EXIT
trap 'exit 130' INT TERM
git diff --quiet src || { echo "TREE NOT CLEAN BEFORE THE RUN"; exit 2; }
for p in "$HERE"/*.patch; do
  n=$(basename "$p" .patch)
  log="$LOGS/$n.log"
  git apply --check "$p" || { echo "$n: PATCH-DOES-NOT-APPLY"; exit 1; }
  active=$p
  git apply "$p" || { echo "$n: PATCH-DID-NOT-APPLY"; exit 1; }
  $MVN test -Dtest="$TESTS" -Dsurefire.failIfNoSpecifiedTests=false -Dskip.installnodepnpm -Dskip.pnpm \
    -Dskip.ui.verify -Dspotless.check.skip -Dcheckstyle.skip -Djacoco.skip > "$log" 2>&1
  rc=$?
  git apply -R "$p" || { echo "$n: COULD NOT REVERT"; exit 3; }
  active=''
  if grep -aq "COMPILATION ERROR" "$log"; then echo "$n: COMPILE-ERROR"; exit 1; fi
  total=$(grep -aE "^\[(INFO|ERROR|WARNING)\] Tests run: [0-9]+, Failures" "$log" | tail -1)
  [ -n "$total" ] || { echo "$n: NO-TEST-RUN (rc=$rc), see $log"; exit 1; }
  failures=$(echo "$total" | sed -E 's/.*Failures: ([0-9]+).*/\1/')
  case "$n" in
    00-*) [ $rc -eq 0 ] || { echo "$n: CONTROL FAILED (rc=$rc) | $total"; exit 1; }
          echo "$n: SURVIVED (rc=$rc) | $total"; continue ;;
  esac
  if [ $rc -eq 0 ]; then echo "$n: SURVIVED | $total"; continue; fi
  [ "$failures" -gt 0 ] || { echo "$n: EXECUTION-ERROR (rc=$rc, errors but no failed assertion), see $log"; exit 1; }
  errors=$(echo "$total" | sed -E 's/.*Errors: ([0-9]+).*/\1/')
  if [ "$errors" -gt 0 ]; then
    expected=$(grep -av '^#' "$HERE/expected-errors.tsv" | awk -F '\t' -v m="$n" '$1 == m { print $2 }')
    [ -n "$expected" ] || { echo "$n: UNEXPECTED-ERROR ($errors errored, none expected), see $log"; exit 1; }
    while IFS= read -r block; do
      echo "$block" | grep -aqE -- "$expected" \
        || { echo "$n: UNEXPECTED-ERROR (an error not matching '$expected'), see $log"; exit 1; }
    done < <(grep -aA3 '<<< ERROR!' "$log" | awk 'BEGIN { RS = "--\n" } { gsub("\n", " "); print }')
  fi
  failed=$(grep -aE "^\[ERROR\]   [A-Za-z]+Tests\.[a-zA-Z_]+" "$log" | sed 's/^\[ERROR\]   //; s/:.*//' | sort -u | tr '\n' ' ')
  echo "$n: KILLED by $failed| $total"
done
echo "logs: $LOGS"
