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
# jpackage layouts differ by OS.
if [[ -d "$bundle/Contents" ]]; then
  # Passed the .app bundle itself (or a path whose Contents is the bundle root).
  app_bundle="$bundle"
elif [[ -d "$bundle/Prismy.app/Contents" ]]; then
  app_bundle="$bundle/Prismy.app"
elif [[ "$(basename "$bundle")" == "Prismy" && -d "$(dirname "$bundle")/Prismy.app/Contents" ]]; then
  # Gradle passes .../app/Prismy while jpackage on macOS writes .../app/Prismy.app.
  app_bundle="$(dirname "$bundle")/Prismy.app"
else
  app_bundle=""
fi

if [[ -n "$app_bundle" ]]; then
  runtime_java="$app_bundle/Contents/runtime/Contents/Home/bin/java"
  app_jars="$app_bundle/Contents/app/*"
  launcher="$app_bundle/Contents/MacOS/Prismy"
elif [[ -x "$bundle/runtime/bin/java$exe" ]]; then
  runtime_java="$bundle/runtime/bin/java$exe"
  app_jars="$bundle/app/*"
  launcher="$bundle/Prismy$exe"
else
  runtime_java="$bundle/lib/runtime/bin/java$exe"
  app_jars="$bundle/lib/app/*"
  launcher="$bundle/bin/Prismy$exe"
fi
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
  "$runtime_java" -cp "$work${classpath_sep}$app_jars" JlinkRuntimeVerifier
fi
# The launcher probe executes the actual packaged runtime and starts DefaultLocalStreamServer
# on a free port; this catches missing JDK modules even when jpackage stripped native commands.
PRISMY_VERIFY_RUNTIME=1 "$launcher"
