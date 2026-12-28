#!/usr/bin/env bash
# The command line, after scripts/build.sh package:  scripts/run.sh --help
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
exec "${JAVA_HOME:+$JAVA_HOME/bin/}java" -Xmx768m -XX:ActiveProcessorCount=2 \
    -Dorg.slf4j.simpleLogger.defaultLogLevel=warn -jar "$BUILD_DIR/wiki-editwar.jar" "$@"
