#!/usr/bin/env bash
# Maven with the right JDK and build folder:  scripts/build.sh package
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
export MAVEN_OPTS="${MAVEN_OPTS:-} -Xmx512m -XX:ActiveProcessorCount=2"
exec mvn -Deditwar.buildDirectory="$BUILD_DIR" "$@"
