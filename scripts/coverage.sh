#!/usr/bin/env bash
# Unit-test coverage (JaCoCo) for the JVM-testable code.
#
# Runs the unit tests, builds the report and prints a per-package summary.
# The HTML report lands in app/build/reports/coverage/test/debug/index.html.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LOCK="$ROOT/.gradle-home/unit-test.lock"
mkdir -p "$(dirname "$LOCK")"

RUN=("$ROOT/scripts/gradle.sh" -Pkotlin.compiler.execution.strategy=in-process \
    :app:testDebugUnitTest :app:createDebugUnitTestCoverageReport)

if command -v flock >/dev/null 2>&1; then
    flock "$LOCK" "${RUN[@]}"
else
    "${RUN[@]}"
fi

REPORT="$ROOT/app/build/reports/coverage/test/debug/report.xml"
echo
echo "Coverage report: $ROOT/app/build/reports/coverage/test/debug/index.html"

command -v python3 >/dev/null 2>&1 || exit 0
python3 - "$REPORT" <<'PY'
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()

def counter(el, kind):
    for c in el.findall('counter'):
        if c.get('type') == kind:
            return int(c.get('missed')), int(c.get('covered'))
    return 0, 0

def pct(missed, covered):
    return 100.0 * covered / (missed + covered) if missed + covered else 100.0

line_m, line_c = counter(root, 'LINE')
branch_m, branch_c = counter(root, 'BRANCH')
print(f"{'scope':52} {'lines':>13} {'line%':>7} {'branch%':>8}")
print(f"{'TOTAL':52} {line_c}/{line_m + line_c:<8} {pct(line_m, line_c):6.1f}% {pct(branch_m, branch_c):7.1f}%")
print()
# A package element already aggregates its classes; counting both would double every number.
for pkg in sorted(root.findall('package'), key=lambda p: -pct(*counter(p, 'LINE'))):
    m, c = counter(pkg, 'LINE')
    bm, bc = counter(pkg, 'BRANCH')
    print(f"{pkg.get('name'):52} {c:6}/{m + c:<6} {pct(m, c):6.1f}% {pct(bm, bc):7.1f}%")
PY
