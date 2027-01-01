#!/bin/bash
# Tests, signs and publishes the version in gradle.properties. Usage: tools/release.sh KEYFILE "What changed"
set -euo pipefail
cd "$(dirname "$0")/.."
prop() { grep "^$1=" gradle.properties | cut -d= -f2 | tr -d '\r'; }
VERSION=$(prop version)
API=$(grep -oE 'int API = [0-9]+' src/main/java/dev/isocommands/Core.java | grep -oE '[0-9]+')
[ -z "$(git status --porcelain)" ] || { echo "Commit your changes first"; exit 1; }
gradle build runGameTest --console=plain
rm -rf build/release
java tools/Sign.java "$1" "build/libs/isocommands-$VERSION.jar" "$VERSION" "$API" "$(prop minecraft_version)" build/release
git push origin HEAD
gh release create "v$VERSION" build/release/* --target "$(git rev-parse HEAD)" --title "$VERSION" --notes "$2"
