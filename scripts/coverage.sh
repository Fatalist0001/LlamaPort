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
import sys, xml.etree.ElementTree as ET, collections
root = ET.parse(sys.argv[1]).getroot()

def counter(el, kind):
    for c in el.findall('counter'):
        if c.get('type') == kind:
            return int(c.get('missed')), int(c.get('covered'))
    return 0, 0

def pct(missed, covered):
    return 100.0 * covered / (missed + covered) if missed + covered else 100.0

print(f"{'scope':52} {'lines':>13} {'line%':>7} {'branch%':>8}")
for kind in ('LINE', 'BRANCH'):
    m, c = counter(root, kind)
    if kind == 'LINE':
        lines = f"{c}/{m + c}"
    else:
        print(f"{'TOTAL':52} {lines:>13} {pct(m, c):6.1f}% {pct(m, c):7.1f}%")

packages = collections.defaultdict(lambda: [0, 0, 0, 0])
for pkg in root.findall('package'):
    agg = packages[pkg.get('name')]
    for el in [pkg] + pkg.findall('class'):
        m, c = counter(el, 'LINE')
        bm, bc = counter(el, 'BRANCH')
        agg[0] += m; agg[1] += c; agg[2] += bm; agg[3] += bc
print()
for name, (m, c, bm, bc) in sorted(packages.items(), key=lambda kv: -pct(*kv[1][:2])):
    print(f"{name:52} {c:6}/{m + c:<6} {pct(m, c):6.1f}% {pct(bm, bc):7.1f}%")
PY
