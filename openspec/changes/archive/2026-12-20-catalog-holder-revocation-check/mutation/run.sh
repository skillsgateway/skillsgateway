#!/bin/bash
# Applies each mutation patch, runs the named tests, records KILLED (tests failed) or SURVIVED, reverts.
# Fails closed: a patch that does not apply, or a build that cannot compile, is reported, never counted as a kill.
cd /home/user/skillsgateway
export JAVA_HOME=~/jdk/jdk25 PATH=~/jdk/jdk25/bin:$PATH
MVN=${MVN:-./mvnw}
M=openspec/changes/archive/2026-12-20-catalog-holder-revocation-check/mutation
TESTS='HeldContentCatalogReachTests,HeldContentStatusTests,IdpBearerMarketplaceScopeTests'
for p in $M/*.patch; do
  n=$(basename $p .patch)
  if ! git apply --check $p; then echo "$n: PATCH-DOES-NOT-APPLY"; exit 1; fi
  git apply $p
  $MVN test -Dtest="$TESTS" -Dsurefire.failIfNoSpecifiedTests=false -Dskip.installnodepnpm -Dskip.pnpm -Dskip.ui.verify -Dspotless.check.skip -Dcheckstyle.skip -Djacoco.skip > /tmp/mut-$n.log 2>&1
  rc=$?
  git apply -R $p
  if grep -q "COMPILATION ERROR" /tmp/mut-$n.log; then echo "$n: COMPILE-ERROR"; exit 1; fi
  failed=$(grep -E "^\[ERROR\]   [A-Za-z]+Tests\.[a-zA-Z_]+" /tmp/mut-$n.log | sed 's/^\[ERROR\]   //; s/:.*//' | sort -u | tr '\n' ' ')
  total=$(grep -E "^\[(INFO|ERROR|WARNING)\] Tests run: [0-9]+, Failures" /tmp/mut-$n.log | tail -1)
  if [ $rc -ne 0 ] && [ -n "$failed" ]; then echo "$n: KILLED by $failed| $total"; else echo "$n: SURVIVED (rc=$rc) | $total"; fi
done
git diff --quiet src || { echo "TREE NOT RESTORED"; exit 1; }
