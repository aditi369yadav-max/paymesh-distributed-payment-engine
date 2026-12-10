#!/usr/bin/env bash
# Compile and test paymesh-domain with only a JDK 21 and the JUnit console launcher (no Maven).
# JUNIT_JAR defaults to the path installed by Ubuntu's "junit5" package.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
junit="${JUNIT_JAR:-/usr/share/java/junit-platform-console-standalone.jar}"
out="$root/target/domain-check"
[[ -f "$junit" ]] || { echo "JUnit console jar not found: $junit (set JUNIT_JAR)" >&2; exit 1; }

mkdir -p "$out"
main="$(mktemp -d "$out/main.XXXXXX")"
test="$(mktemp -d "$out/test.XXXXXX")"

javac --release 21 -Xlint:all -Werror -d "$main" \
    $(find "$root/paymesh-domain/src/main/java" -name '*.java')
javac --release 21 -d "$test" -cp "$main:$junit" \
    $(find "$root/paymesh-domain/src/test/java" -name '*.java')
java -jar "$junit" execute --class-path "$main:$test" --scan-class-path --details=tree --disable-banner
