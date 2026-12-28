# Sourced by build.sh and run.sh: picks a JDK 21 and the build folder, and moves to the project folder.
cd "$(dirname "${BASH_SOURCE[0]}")/.."
homebrew_jdk=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
if [[ -z "${JAVA_HOME:-}" && -d "$homebrew_jdk" ]]; then export JAVA_HOME="$homebrew_jdk"; fi

# Java separates class path entries with ":", so it cannot run from a folder with one in its name.
default_build_dir="$PWD/target"
if [[ "$PWD" == *:* ]]; then default_build_dir="${TMPDIR:-/tmp}/wiki-editwar-build-$UID"; fi
BUILD_DIR="${EW_BUILD_DIR:-$default_build_dir}"
