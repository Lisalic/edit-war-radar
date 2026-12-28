#!/usr/bin/env bash
# Runs the live engine through simulated days made of a real recording, and writes hourly sizes and heap to OUT.
# Needs recordings data/raw/stream-*.jsonl.gz made with "scripts/run.sh record".
#   scripts/simulate_day.sh [HOURS=48] [OUT=results/simulated-day]
set -euo pipefail
here="$(dirname "${BASH_SOURCE[0]}")"
hours="${1:-48}"
out="${2:-results/simulated-day}"
exec bash "$here/build.sh" -q test -Dtest=SimulatedDayTest -Dew.sim.hours="$hours" -Dew.sim.out="$out" \
    -Dew.sim.data="$out/compact.tsv.gz" -Dew.sim.command="scripts/simulate_day.sh $hours $out" \
    -Dew.sim.machine="$(uname -srm)"
