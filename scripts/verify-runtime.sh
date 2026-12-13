#!/usr/bin/env bash
set -euo pipefail
bundle="${1:?bundle path required}"
java_home="${2:?java home required}"
work="$(mktemp -d /tmp/prismy-jlink-verify.XXXXXX)"
trap 'rm -rf "$work"' EXIT
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) exe=".exe" ;;
  *) exe="" ;;
esac
runtime_java="$bundle/lib/runtime/bin/java$exe"
launcher="$bundle/bin/Prismy$exe"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) classpath_sep=";" ;;
  *) classpath_sep=":" ;;
esac
if [[ -x "$runtime_java" ]]; then
  "$runtime_java" --list-modules | grep -q '^jdk.httpserver@' || {
    echo "jdk.httpserver missing in packaged runtime/bin/java" >&2
    exit 1
  }
  "$java_home/bin/javac$exe" -d "$work" "$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/tools/JlinkRuntimeVerifier.java"
  "$runtime_java" -cp "$work${classpath_sep}$bundle/lib/app/*" JlinkRuntimeVerifier
fi
# The launcher probe executes the actual packaged runtime and starts DefaultLocalStreamServer
# on a free port; this catches missing JDK modules even when jpackage stripped native commands.
PRISMY_VERIFY_RUNTIME=1 "$bundle/bin/Prismy"
