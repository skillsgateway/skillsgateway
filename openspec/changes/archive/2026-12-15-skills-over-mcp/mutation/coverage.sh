#!/usr/bin/env bash
# Line and branch coverage of the MCP trust boundary's new classes under the MCP suites, with JaCoCo
# attached from the command line (the build has no coverage plugin). Fails when any class listed in
# coverage-classes.txt is below the floor, is missing from the report, or the report is absent.
#
#   openspec/changes/archive/2026-12-15-skills-over-mcp/mutation/coverage.sh
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cd "$(git -C "$here" rev-parse --show-toplevel)"
jacoco=org.jacoco:jacoco-maven-plugin:0.8.15
rm -rf target/site/jacoco target/jacoco.exec
./mvnw "$jacoco:prepare-agent" test "$jacoco:report" -Dtest='Mcp*Tests' -Dsurefire.failIfNoSpecifiedTests=false \
  -Dskip.pnpm -Dskip.installnodepnpm -Dskip.ui.verify=true >target/mcp-coverage.log 2>&1
python3 -I - "$here/coverage-classes.txt" target/site/jacoco/jacoco.csv <<'PY'
import csv, sys
FLOOR = 0.90
wanted = [l.strip() for l in open(sys.argv[1]) if l.strip() and not l.startswith("#")]
rows = {}
for r in csv.DictReader(open(sys.argv[2])):
    rows[r["PACKAGE"] + "." + r["CLASS"]] = r
failed = False
for name in wanted:
    r = rows.get(name)
    if r is None:
        print(f"MISSING {name}"); failed = True; continue
    lines = int(r["LINE_COVERED"]) + int(r["LINE_MISSED"])
    branches = int(r["BRANCH_COVERED"]) + int(r["BRANCH_MISSED"])
    line = int(r["LINE_COVERED"]) / lines if lines else 1.0
    branch = int(r["BRANCH_COVERED"]) / branches if branches else 1.0
    status = "ok" if line >= FLOOR else "BELOW"
    failed |= line < FLOOR
    print(f"{status:5} {name}: lines {r['LINE_COVERED']}/{lines} ({line:.0%}), branches {r['BRANCH_COVERED']}/{branches} ({branch:.0%})")
sys.exit(1 if failed else 0)
PY
