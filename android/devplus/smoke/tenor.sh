#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
curl -fsSL --retry 2 https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar -o "$work/json.jar"
echo "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed  $work/json.jar" | sha256sum -c -
kotlinc -cp "$work/json.jar" ../app/src/main/java/ly/anoma/hex/keyboard/Tenor.kt smoke/Tenor.kt -include-runtime -d "$work/check.jar"
java -cp "$work/check.jar:$work/json.jar" ly.anoma.hex.smoke.TenorKt
